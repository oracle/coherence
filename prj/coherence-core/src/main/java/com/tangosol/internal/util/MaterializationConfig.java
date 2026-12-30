/*
 * Copyright (c) 2000, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.internal.util;

import com.tangosol.coherence.config.builder.InstanceBuilder;
import com.tangosol.coherence.config.builder.ParameterizedBuilder;
import com.tangosol.coherence.config.builder.StaticFactoryInstanceBuilder;
import com.tangosol.config.ConfigurationException;
import com.tangosol.config.expression.Expression;
import com.tangosol.config.expression.ExpressionParser;
import com.tangosol.config.expression.ParameterResolver;
import com.tangosol.config.xml.ElementProcessor;
import com.tangosol.config.xml.ProcessingContext;
import com.tangosol.io.internal.SerializationAllowlist;
import com.tangosol.run.xml.XmlElement;
import com.tangosol.util.MaterializationUnitCalculator;
import com.tangosol.util.ValueCopier;

import java.text.ParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Resolved materialization settings. Absence of the element means no
 * configuration. Zero is the internal sentinel for an omitted limit only.
 * Never store mutable policy state on a shared scheme.
 */
public record MaterializationConfig(boolean eager, boolean assumeImmutable,
                                    long highUnits, Materializations.Weigher weigher,
                                    Factory<ValueCopier> copier, Factory<MaterializationUnitCalculator> calculator)
    {
    /** Optional capability of a primary backing-map manager, never a backup manager. */
    public interface Provider
        {
        /** Resolve settings for the named cache, or null when absent. */
        MaterializationConfig getMaterializationConfig(String cacheName);
        }

    /** Return a fresh per-cache budget, or null for unlimited retention. */
    public Materializations.Budget newBudget()
        {
        return newBudget(null);
        }

    /** Realize application code only at storage startup, never during scheme validation. */
    public Materializations.Budget newBudget(ClassLoader loader)
        {
        if (calculator != null)
            {
            MaterializationUnitCalculator cost = calculator.create(loader);
            return new Materializations.Budget(highUnits, (key, length, value) -> cost.calculateUnits(value));
            }
        return highUnits == 0 ? null : new Materializations.Budget(highUnits, weigher);
        }

    /** Return a storage-local copier or null if none is configured. */
    public ValueCopier newCopier(ClassLoader loader)
        {
        return copier == null ? null : copier.create(loader);
        }

    /** A builder bound to this mapping's resolver, not to its class loader. */
    public record Factory<T>(String name, ParameterizedBuilder<?> builder, ParameterResolver resolver, Class<T> type)
        {
        T create(ClassLoader loader)
            {
            if (builder.getClass() != InstanceBuilder.class && builder.getClass() != StaticFactoryInstanceBuilder.class)
                {
                checkAllowed(builder.getClass());
                }

            // check the actual class resolved by the builder before invoking its
            // constructor or factory, without evaluating a class-name expression twice
            ClassLoader checked = new ClassLoader(com.tangosol.util.Base.ensureClassLoader(loader))
                {
                @Override
                public Class<?> loadClass(String className) throws ClassNotFoundException
                    {
                    Class<?> target = super.loadClass(className);
                    checkAllowed(target);
                    return target;
                    }
                };
            Object instance = builder.realize(resolver, checked, null);
            if (!type.isInstance(instance))
                {
                throw new ConfigurationException("Invalid materialization-cache " + name,
                        "Configure an instance of " + type.getName());
                }
            checkAllowed(instance.getClass());
            return type.cast(instance);
            }

        private void checkAllowed(Class<?> target)
            {
            if (!SerializationAllowlist.isAllowed(target))
                {
                throw new ConfigurationException("Disallowed materialization-cache " + name + ": " + target.getName(),
                        "Register the trusted implementation in META-INF/coherence/security-config.xml.");
                }
            }
        }

    /**
     * Compile the scheme once, then evaluate macros against each cache's
     * resolver. The legacy factory uses the same parser after scheme expansion.
     */
    public static final class Processor
            implements ElementProcessor<Expression<MaterializationConfig>>
        {
        @Override
        public Expression<MaterializationConfig> process(ProcessingContext context, XmlElement element)
            {
            if (!element.getString().isBlank() || !element.getAttributeMap().isEmpty())
                {
                throw invalid("materialization-cache", "Specify settings as child elements.");
                }

            ExpressionParser parser = context.getExpressionParser();
            Map<String, Expression<String>> fields = new HashMap<>();
            Map<String, ParameterizedBuilder<?>> builders = new HashMap<>();
            for (Object child : element.getElementList())
                {
                XmlElement xml  = (XmlElement) child;
                String     name = xml.getName();
                if ("value-copier".equals(name) || "unit-calculator".equals(name) && !xml.getElementList().isEmpty())
                    {
                    if (builders.containsKey(name) || fields.containsKey(name) || !xml.getString().isBlank()
                            || !xml.getAttributeMap().isEmpty() || xml.getElementList().size() != 1
                            || xml.getElement("instance") == null
                            || !(context.processOnlyElementOf(xml) instanceof ParameterizedBuilder<?> builder))
                        {
                        throw invalid(name, "Supply a single instance builder.");
                        }
                    builders.put(name, builder);
                    continue;
                    }
                if (builders.containsKey(name) || !FIELDS.contains(name))
                    {
                    throw invalid(name, "Unsupported materialization-cache setting.");
                    }
                if (fields.containsKey(name) || !xml.getElementList().isEmpty()
                        || !xml.getAttributeMap().isEmpty() || xml.getString().isBlank())
                    {
                    throw invalid(name, "Specify one non-empty scalar value.");
                    }
                try
                    {
                    fields.put(name, parser.parse(xml.getString().trim(), String.class));
                    }
                catch (ParseException e)
                    {
                    throw new ConfigurationException("Invalid materialization-cache " + name,
                            "Check the parameter expression.", e);
                    }
                }

            return resolver -> resolve(fields, builders, resolver);
            }

        private static MaterializationConfig resolve(Map<String, Expression<String>> fields,
                                                     Map<String, ParameterizedBuilder<?>> builders,
                                                     ParameterResolver resolver)
            {
            boolean eager = switch (value(fields, resolver, "population", "lazy"))
                {
                case "lazy"  -> false;
                case "eager" -> true;
                default      -> throw invalid("population", "Use lazy or eager.");
                };
            boolean immutable = switch (value(fields, resolver, "assume-immutable", "false"))
                {
                case "false" -> false;
                case "true"  -> true;
                default      -> throw invalid("assume-immutable", "Use true or false.");
                };
            Materializations.Weigher weigher = switch (value(fields, resolver, "unit-calculator", "fixed"))
                {
                case "fixed"  -> Materializations.FIXED;
                case "binary" -> Materializations.BINARY;
                default       -> throw invalid("unit-calculator", "Use fixed or binary.");
                };

            String units = value(fields, resolver, "high-units", null);
            long   limit = 0;
            if (units != null)
                {
                try
                    {
                    limit = Long.parseLong(units);
                    }
                catch (NumberFormatException e)
                    {
                    throw invalid("high-units", LIMIT_ADVICE);
                    }
                if (limit <= 0)
                    {
                    throw invalid("high-units", LIMIT_ADVICE);
                    }
                }
            var copier = builders.get("value-copier");
            var calculator = builders.get("unit-calculator");
            if (immutable && copier != null)
                {
                throw invalid("value-copier", "Do not configure a copier with assume-immutable enabled.");
                }
            if (calculator != null && limit == 0)
                {
                throw invalid("unit-calculator", "A custom calculator requires high-units.");
                }
            return new MaterializationConfig(eager, immutable, limit, weigher,
                    copier == null ? null : new Factory<>("value-copier", copier, resolver, ValueCopier.class),
                    calculator == null ? null : new Factory<>("unit-calculator", calculator, resolver, MaterializationUnitCalculator.class));
            }

        private static String value(Map<String, Expression<String>> fields, ParameterResolver resolver,
                                    String name, String fallback)
            {
            Expression<String> expr = fields.get(name);
            if (expr == null)
                {
                return fallback;
                }
            String result;
            try
                {
                result = expr.evaluate(resolver);
                }
            catch (RuntimeException e)
                {
                throw new ConfigurationException("Cannot resolve materialization-cache " + name,
                        "Check the cache parameters.", e);
                }
            if (result == null || result.isBlank())
                {
                throw invalid(name, "Supply a non-empty value.");
                }
            return result.trim();
            }

        private static ConfigurationException invalid(String name, String advice)
            {
            return new ConfigurationException("Invalid materialization-cache setting: " + name, advice);
            }

        private static final Set<String> FIELDS = Set.of("population", "assume-immutable", "unit-calculator", "high-units");
        private static final String LIMIT_ADVICE = "Supply a positive integer count or byte count, or omit the limit.";
        }
    }
