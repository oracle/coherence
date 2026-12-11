/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof.generator;

import com.oracle.coherence.common.schema.ClassFileSchemaSource;
import com.oracle.coherence.common.schema.Schema;
import com.oracle.coherence.common.schema.SchemaBuilder;

import com.tangosol.io.Evolvable;
import com.tangosol.io.pof.EvolvableHolder;
import com.tangosol.io.pof.EvolvableObject;
import com.tangosol.io.pof.generator.fixtures.PackageLeaf;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofSerializer;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableTypeSerializer;
import com.tangosol.io.pof.SimplePofContext;
import com.tangosol.io.pof.schema.annotation.Portable;
import com.tangosol.io.pof.schema.annotation.PortableArray;
import com.tangosol.io.pof.schema.annotation.PortableList;
import com.tangosol.io.pof.schema.annotation.PortableMap;
import com.tangosol.io.pof.schema.annotation.PortableType;
import com.tangosol.util.Binary;
import com.tangosol.util.ExternalizableHelper;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.tangosol.internal.asm.ClassReader;
import com.tangosol.internal.asm.ClassVisitor;
import com.tangosol.internal.asm.ClassWriter;
import com.tangosol.internal.asm.MethodVisitor;
import com.tangosol.internal.asm.Opcodes;

import static org.junit.Assert.*;

/**
 * Regression tests for defaults in generated deserialization constructors.
 *
 * @author Aleks Seovic  2026.10.27
 * @since 26.10
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public class PortableTypeDefaultsTest
    {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldUseOwnNoArgumentConstructorIncludingThisDelegation() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(OwnDefaults.class);
        Class<?> type = loader.loadClass(OwnDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2100);
        assertDefaults(value);
        assertEquals(1, type.getField("initializations").get(value));
        }

    @Test
    public void shouldInitializeFieldsAfterSuperNoArgumentConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(SuperDefaults.class);
        Class<?> type = loader.loadClass(SuperDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2101);
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        assertEquals(3, type.getField("retries").get(value));
        assertEquals(3, type.getField("originalRetries").get(value));
        assertEquals(1, type.getField("initializations").get(value));
        assertEquals(42, type.getField("baseValue").get(value));
        }

    @Test
    public void shouldInitializeFieldsAfterPortableSuperclassConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, PortableChild.class);
        Class<?> type = loader.loadClass(PortableChild.class.getName());
        Object value = fromOldData(loader.context(), type, 2102, 2103);
        assertEquals(BigDecimal.TEN, type.getField("baseAmount").get(value));
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        assertEquals(1, type.getField("initializations").get(value));
        }

    @Test
    public void shouldPreserveImplicitConstructorDefaultsInPortableChild() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, ImplicitChild.class);
        Class<?> type = loader.loadClass(ImplicitChild.class.getName());
        Object value = fromOldData(loader.context(), type, 2102, 2114);
        assertEquals(BigDecimal.TEN, type.getField("baseAmount").get(value));
        assertEquals(7, type.getField("count").get(value));
        assertEquals(8, type.getField("next").get(value));
        }

    @Test
    public void shouldPreserveImplicitInitializerBranchEndingAtReturn() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, ImplicitBranch.class);
        Class<?> type = loader.loadClass(ImplicitBranch.class.getName());
        Object value = fromOldData(loader.context(), type, 2102, 2116);
        assertEquals(9, type.getField("count").get(value));
        }

    @Test
    public void shouldExcludeTryCatchStartingAtConstructorBody() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(TryBody.class);
        Class<?> type = loader.loadClass(TryBody.class.getName());
        Object value = fromOldData(loader.context(), type, 2115);
        assertEquals(7, type.getField("count").get(value));
        }

    @Test
    public void shouldPreserveExplicitReaderConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ExplicitDefaults.class);
        Class<?> type = loader.loadClass(ExplicitDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2104);
        assertEquals(BigDecimal.ONE, type.getField("amount").get(value));
        }

    @Test
    public void shouldPreferAvailableSuperclassReaderConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ReaderChild.class);
        Class<?> type = loader.loadClass(ReaderChild.class.getName());
        Object value = fromOldData(loader.context(), type, 2105);
        assertEquals(17, type.getField("baseValue").get(value));
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        }

    @Test
    public void shouldPreserveActualZeroFalseAndReplaceReferenceNull() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(OwnDefaults.class);
        SimplePofContext context = loader.context();
        Class<?> type = loader.loadClass(OwnDefaults.class.getName());
        Object original = type.getConstructor().newInstance();
        type.getField("retries").set(original, 0);
        type.getField("enabled").set(original, false);
        type.getField("amount").set(original, null);
        type.getField("tags").set(original, new ArrayList<>(List.of("wire")));
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertEquals(0, type.getField("retries").get(copy));
        assertEquals(false, type.getField("enabled").get(copy));
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(copy));
        assertEquals(List.of("wire"), type.getField("tags").get(copy));
        }

    @Test
    public void shouldDistinguishNullAndEmptyContainersInReadableVersion() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(OwnDefaults.class);
        Class<?> type = loader.loadClass(OwnDefaults.class.getName());
        SimplePofContext context = loader.context();
        Object value = type.getConstructor().newInstance();
        type.getField("tags").set(value, null);
        type.getField("counts").set(value, null);
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value, context), context);
        assertEquals(List.of("seed"), type.getField("tags").get(copy));
        assertEquals(Map.of("seed", 1), type.getField("counts").get(copy));

        type.getField("tags").set(value, List.of());
        type.getField("counts").set(value, Map.of());
        copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value, context), context);
        assertEquals(List.of(), type.getField("tags").get(copy));
        assertEquals(Map.of(), type.getField("counts").get(copy));
        }

    @Test
    public void shouldRejectMissingSuperclassConstructorDuringInstrumentation() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(InvalidChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(InvalidChild.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("no accessible superclass"));
        assertTrue(error.getMessage(), error.getMessage().contains("explicit constructor taking PofReader"));
        }

    @Test
    public void shouldPreserveInitializerControlFlowAndFieldsDeclaredAfterConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ConditionalDefaults.class);
        Class<?> type = loader.loadClass(ConditionalDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2107);
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        assertEquals(5, type.getField("after").get(value));
        }

    @Test
    public void shouldRejectUnavailableInitializerBoundaries() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(true, SuperDefaults.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(SuperDefaults.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("line information"));
        }

    @Test
    public void shouldRemapInitializerLocalVariables() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(LocalDefaults.class);
        Class<?> type = loader.loadClass(LocalDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2108);
        assertEquals(3, type.getField("retries").get(value));
        }

    @Test
    public void shouldUsePrivateOwnNoArgumentConstructor() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PrivateDefaults.class);
        Class<?> type = loader.loadClass(PrivateDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2109);
        assertEquals(BigDecimal.ONE, type.getField("amount").get(value));
        }

    @Test
    public void shouldLocateSuperCallAfterConstructingSuperclassArguments() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ArgumentDefaults.class);
        Class<?> type = loader.loadClass(ArgumentDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2110);
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        }

    @Test
    public void shouldCopyInitializerExceptionHandlers() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(HandlerDefaults.class);
        Class<?> type = loader.loadClass(HandlerDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2111);
        assertEquals("default", type.getField("name").get(value));
        }

    @Test
    public void shouldRejectAmbiguousSingleLineInitialization() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(SingleLineDefaults.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(SingleLineDefaults.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("source boundaries"));
        }

    @Test
    public void shouldExcludeParameterizedConstructorBodyAssignments() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(BodyDefaults.class);
        Class<?> type = loader.loadClass(BodyDefaults.class.getName());
        Object value = fromOldData(loader.context(), type, 2113);
        assertEquals(0, type.getField("count").get(value));
        }

    @Test
    public void shouldResolveSuperclassFromDirectoryInstrumentationClasspath() throws Exception
        {
        assertDependencyClasspath(false);
        }

    @Test
    public void shouldResolveSuperclassFromSingleClassInstrumentationClasspath() throws Exception
        {
        assertDependencyClasspath(true);
        }

    private void assertDependencyClasspath(boolean singleClass) throws Exception
        {
        DefaultsLoader schemaLoader = new DefaultsLoader(SuperDefaults.class);
        Path classes = temporaryFolder.newFolder("classes").toPath();
        Path childFile = copyClass(classes, SuperDefaults.class);
        byte[] original = Files.readAllBytes(childFile);
        Path dependency = jarClass(NonPortableBase.class);
        String parentResource = classResource(NonPortableBase.class);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        byte[] instrumented;
        try
            {
            Thread.currentThread().setContextClassLoader(new ClassLoader(previous)
                {
                @Override
                public InputStream getResourceAsStream(String name)
                    {
                    return parentResource.equals(name) ? null : super.getResourceAsStream(name);
                    }
                });
            if (singleClass)
                {
                instrumented = PortableTypeGenerator.instrumentClass(childFile.toFile(), original, 0,
                        original.length, new Properties(),
                        Map.of("schema", schemaLoader.f_schema, "libs", List.of(dependency.toFile())));
                }
            else
                {
                PortableTypeGenerator.instrumentClasses(classes.toFile(), schemaLoader.f_schema, false,
                        new PortableTypeGenerator.NullLogger(), List.of(dependency.toFile()));
                instrumented = Files.readAllBytes(childFile);
                }
            }
        finally
            {
            Thread.currentThread().setContextClassLoader(previous);
            }
        Class<?> type = new PortableTypeGeneratorTest.ByteArrayClassLoader(
                Map.of(SuperDefaults.class.getName(), instrumented)).findClass(SuperDefaults.class.getName());
        SimplePofContext context = new SimplePofContext();
        context.registerUserType(2101, type, new PortableTypeSerializer(2101, type));
        Object value = fromOldData(context, type, 2101);
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        }

    @Test
    public void shouldRejectUninstrumentedPortableSuperclassInDependencyJar() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, PortableChild.class);
        Path classes = temporaryFolder.newFolder("classes").toPath();
        Path childFile = copyClass(classes, PortableChild.class);
        byte[] original = Files.readAllBytes(childFile);
        Path jar = jarClass(PortableBase.class);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false,
                        new PortableTypeGenerator.NullLogger(), List.of(jar.toFile())));
        assertTrue(error.getMessage(), error.getMessage().contains(PortableBase.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("no accessible PofReader constructor"));
        assertArrayEquals(original, Files.readAllBytes(childFile));
        }

    @Test
    public void shouldRejectInheritedFieldWriteInChildInitializer()
        {
        for (Class<?> fixture : List.of(InheritedWrite.class, HelperWrite.class, SetterWrite.class))
            {
            DefaultsLoader loader = new DefaultsLoader(PortableBase.class, fixture);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> loader.loadClass(fixture.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("writes inherited field baseAmount"));
            }
        }

    @Test
    public void shouldExcludeExplicitNoArgBodySharingReturnLine() throws Exception
        {
        for (Class<?> fixture : List.of(ExplicitChild.class, SoleExplicitChild.class))
            {
            DefaultsLoader loader = new DefaultsLoader(PortableBase.class, fixture);
            SimplePofContext context = loader.context();
            Class<?> type = loader.loadClass(fixture.getName());
            Object original = type.getConstructor().newInstance();
            type.getField("baseAmount").set(original, BigDecimal.TEN);
            Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
            assertEquals(BigDecimal.TEN, type.getField("baseAmount").get(copy));
            assertEquals(1, type.getField("registrations").getInt(null));
            }
        }

    @Test
    public void shouldRejectAmbiguousSoleConstructorWithoutSources() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, SoleExplicitChild.class);
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(classResource(SoleExplicitChild.class)))
            {
            PortableTypeGenerator generator = new PortableTypeGenerator(loader.f_schema, in);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> generator.instrumentClass(PortableBase.class.getName()::equals));
            assertTrue(error.getMessage(), error.getMessage().contains("ambiguous no-argument constructor"));
            }
        }

    @Test
    public void shouldInstrumentSingleFilesInEitherHierarchyOrder() throws Exception
        {
        for (boolean childFirst : List.of(true, false))
            {
            Path classes = temporaryFolder.newFolder().toPath();
            Map<Class<?>, Path> files = Map.of(PortableBase.class, copyClass(classes, PortableBase.class),
                    ExplicitChild.class, copyClass(classes, ExplicitChild.class));
            List<Class<?>> order = childFirst ? List.of(ExplicitChild.class, PortableBase.class)
                                              : List.of(PortableBase.class, ExplicitChild.class);
            Map<String, byte[]> results = new HashMap<>();
            for (Class<?> fixture : order)
                {
                Path file = files.get(fixture);
                byte[] bytes = Files.readAllBytes(file);
                byte[] updated = PortableTypeGenerator.instrumentClass(file.toFile(), bytes, 0, bytes.length,
                        new Properties(), Map.of("scheduledClasses", Set.of(PortableBase.class.getName(), ExplicitChild.class.getName())));
                assertNotNull(updated);
                Files.write(file, updated);
                results.put(fixture.getName(), updated);
                }

            try (PortableTypeGeneratorTest.ByteArrayClassLoader loader =
                         new PortableTypeGeneratorTest.ByteArrayClassLoader(results))
                {
                Class<?> parent = loader.findClass(PortableBase.class.getName());
                Class<?> child  = loader.findClass(ExplicitChild.class.getName());
                SimplePofContext context = new SimplePofContext();
                context.registerUserType(2102, parent, new PortableTypeSerializer(2102, parent));
                context.registerUserType(2118, child, new PortableTypeSerializer(2118, child));
                Object copy = fromOldData(context, child, 2102, 2118);
                assertEquals(BigDecimal.TEN, child.getField("baseAmount").get(copy));
                assertEquals(0, child.getField("registrations").getInt(null));
                }
            }
        }

    @Test
    public void shouldRejectReaderOnlyPortableParentInJar() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ReaderOnlyParent.class, ReaderOnlyChild.class, OwnReaderChild.class);
        Path jar = jarClass(ReaderOnlyParent.class);
        for (Class<?> fixture : List.of(ReaderOnlyChild.class, OwnReaderChild.class))
            {
            Path classes = temporaryFolder.newFolder().toPath();
            Path file = copyClass(classes, fixture);
            byte[] original = Files.readAllBytes(file);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false,
                            new PortableTypeGenerator.NullLogger(), List.of(jar.toFile())));
            assertTrue(error.getMessage(), error.getMessage().contains(ReaderOnlyParent.class.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("getEvolvableHolder"));
            assertArrayEquals(original, Files.readAllBytes(file));
            }
        }

    @Test
    public void shouldRequireEachDelegatedMethodOnExternalParent() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, PortableChild.class);
        byte[] parent;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(classResource(PortableBase.class)))
            {
            PortableTypeGenerator generator = new PortableTypeGenerator(loader.f_schema, in);
            assertTrue(generator.instrumentClass());
            parent = generator.getClassBytes();
            }
        for (String omit : List.of("", "getEvolvableHolder", "getEvolvable", "writeExternal"))
            {
            ClassWriter out = new ClassWriter(0);
            new ClassReader(parent).accept(new ClassVisitor(Opcodes.ASM9, out)
                {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions)
                    {
                    return omit.equals(name) ? null : super.visitMethod(access, name, desc, signature, exceptions);
                    }
                }, 0);

            Path jar = jarClass(PortableBase.class, out.toByteArray());
            Path classes = temporaryFolder.newFolder().toPath();
            Path child = copyClass(classes, PortableChild.class);
            byte[] original = Files.readAllBytes(child);
            if (omit.isEmpty())
                {
                PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false,
                        new PortableTypeGenerator.NullLogger(), List.of(jar.toFile()));
                assertFalse(Arrays.equals(original, Files.readAllBytes(child)));
                }
            else
                {
                IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                        () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false,
                                new PortableTypeGenerator.NullLogger(), List.of(jar.toFile())));
                assertTrue(error.getMessage(), error.getMessage().contains("no concrete public " + omit));
                assertArrayEquals(original, Files.readAllBytes(child));
                }
            }
        }

    @Test
    public void shouldRejectThisEscapingToAnExternalInitializer()
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, EscapingChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(EscapingChild.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("passes restored state to reset"));
        }

    @Test
    public void shouldRejectUncheckedOverrideBeforeReplayingInitializer() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, VirtualChild.class, OverridingLeaf.class);
        SimplePofContext context = loader.context();
        Class<?> type = loader.loadClass(OverridingLeaf.class.getName());
        Object original = type.getConstructor().newInstance();
        type.getField("baseAmount").set(original, BigDecimal.TEN);
        Binary wire = ExternalizableHelper.toBinary(original, context);
        Exception error = assertThrows(Exception.class, () -> ExternalizableHelper.fromBinary(wire, context));
        Throwable cause = error;
        while (cause.getCause() != null && !String.valueOf(cause.getMessage()).contains("unchecked override of initialize"))
            {
            cause = cause.getCause();
            }
        assertTrue(error.toString(), String.valueOf(cause.getMessage()).contains("unchecked override of initialize"));
        assertEquals(1, type.getField("calls").getInt(null));
        }

    @Test
    public void shouldAllowWritingASeparateParentInstance() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, OtherChild.class);
        SimplePofContext context = loader.context();
        Class<?> type = loader.loadClass(OtherChild.class.getName());
        Object original = type.getConstructor().newInstance();
        type.getField("baseAmount").set(original, BigDecimal.valueOf(42));
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertEquals(BigDecimal.valueOf(42), type.getField("baseAmount").get(copy));
        assertEquals(BigDecimal.ONE, type.getField("baseAmount").get(type.getField("other").get(copy)));
        }

    @Test
    public void shouldResolveEvolvableByTypeIdWhenHolderIsEmpty() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, ExplicitChild.class);
        SimplePofContext context = loader.context();
        Class<?> child = loader.loadClass(ExplicitChild.class.getName());
        EvolvableObject value = (EvolvableObject) child.getConstructor().newInstance();
        assertTrue(value.getEvolvableHolder().isEmpty());
        assertEquals(0, value.getEvolvable(2118).getImplVersion());
        assertEquals(2, value.getEvolvable(2102).getImplVersion());
        assertTrue(value.getEvolvableHolder().isEmpty());
        child.getField("baseAmount").set(value, BigDecimal.valueOf(42));
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value, context), context);
        assertEquals(BigDecimal.valueOf(42), child.getField("baseAmount").get(copy));
        assertSame(value.getEvolvable(9999), value.getEvolvableHolder().get(9999));
        }

    @Test
    public void shouldReplayVerifiedInterfaceDefaultMethod() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, InterfaceChild.class);
        Class<?> type = loader.loadClass(InterfaceChild.class.getName());
        Object value = fromOldData(loader.context(), type, 2102, 2129);
        assertEquals(7, type.getField("count").getInt(value));
        assertEquals(BigDecimal.TEN, type.getField("baseAmount").get(value));
        }

    @Test
    public void shouldRetainInitializerOnConstructorDeclarationLine() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, SharedLine.class);
        Class<?> type = loader.loadClass(SharedLine.class.getName());
        Object value = fromOldData(loader.context(), type, 2102, 2130);
        assertEquals(5, type.getField("first").getInt(value));
        assertEquals(7, type.getField("second").getInt(value));
        }

    @Test
    public void shouldRejectUnscheduledRawSiblingInSingleClassMode() throws Exception
        {
        Path classes = temporaryFolder.newFolder().toPath();
        copyClass(classes, PortableBase.class);
        Path file = copyClass(classes, ExplicitChild.class);
        byte[] bytes = Files.readAllBytes(file);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> PortableTypeGenerator.instrumentClass(file.toFile(), bytes, 0, bytes.length, new Properties()));
        assertTrue(error.getMessage(), error.getMessage().contains("no accessible PofReader constructor"));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        }

    @Test
    public void shouldAcceptSourceRootsOnGeneratorCommandLine() throws Exception
        {
        Path classes = temporaryFolder.newFolder().toPath();
        Path parent = copyClass(classes, PortableBase.class);
        Path child = copyClass(classes, ImplicitChild.class);
        PortableTypeGenerator.main(new String[] {classes.toString(), "--source-path",
                classes + File.pathSeparator + "src/test/java"});
        try (var loader = new PortableTypeGeneratorTest.ByteArrayClassLoader(Map.of(
                PortableBase.class.getName(), Files.readAllBytes(parent), ImplicitChild.class.getName(), Files.readAllBytes(child))))
            {
            Class<?> base = loader.findClass(PortableBase.class.getName());
            Class<?> type = loader.findClass(ImplicitChild.class.getName());
            SimplePofContext context = new SimplePofContext();
            context.registerUserType(2102, base, new PortableTypeSerializer(2102, base));
            context.registerUserType(2114, type, new PortableTypeSerializer(2114, type));
            Object value = fromOldData(context, type, 2102, 2114);
            assertEquals(7, type.getField("count").getInt(value));
            assertEquals(8, type.getField("next").getInt(value));
            }
        }

    @Test
    public void shouldRejectFinalWriterBeforeEmittingChildBytecode() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, PortableChild.class);
        byte[] parent = instrumentRoot(loader, PortableBase.class);
        ClassWriter out = new ClassWriter(0);
        new ClassReader(parent).accept(new ClassVisitor(Opcodes.ASM9, out)
            {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions)
                {
                return super.visitMethod("writeExternal".equals(name) ? access | Opcodes.ACC_FINAL : access,
                        name, desc, signature, exceptions);
                }
            }, 0);
        Path classes = temporaryFolder.newFolder().toPath();
        Path file = copyClass(classes, PortableChild.class);
        byte[] original = Files.readAllBytes(file);
        Path jar = jarClass(PortableBase.class, out.toByteArray());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false,
                        new PortableTypeGenerator.NullLogger(), List.of(jar.toFile())));
        assertTrue(error.getMessage(), error.getMessage().contains("final " + PortableBase.class.getName() + ".writeExternal"));
        assertArrayEquals(original, Files.readAllBytes(file));
        }

    @Test
    public void shouldRequireEachExternalPortableLevelToHandleItsOwnFields() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, Middle.class, Bottom.class);
        Path grand = jarClass(PortableBase.class, instrumentRoot(loader, PortableBase.class));
        Path middleClasses = temporaryFolder.newFolder().toPath();
        Path middle = copyClass(middleClasses, Middle.class);
        Path classes = temporaryFolder.newFolder().toPath();
        Path child = copyClass(classes, Bottom.class);
        byte[] original = Files.readAllBytes(child);
        var log = new PortableTypeGenerator.NullLogger();
        Path raw = jarClass(Middle.class, Files.readAllBytes(middle));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false, log,
                        List.of(raw.toFile(), grand.toFile())));
        assertTrue(error.getMessage(), error.getMessage().contains(Middle.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("for its type"));
        assertArrayEquals(original, Files.readAllBytes(child));

        PortableTypeGenerator.instrumentClasses(middleClasses.toFile(), loader.f_schema, false, log, List.of(grand.toFile()));
        Path instrumented = jarClass(Middle.class, Files.readAllBytes(middle));
        PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema, false, log,
                List.of(instrumented.toFile(), grand.toFile()));
        try (var types = new PortableTypeGeneratorTest.ByteArrayClassLoader(Map.of(
                PortableBase.class.getName(), instrumentRoot(loader, PortableBase.class),
                Middle.class.getName(), Files.readAllBytes(middle), Bottom.class.getName(), Files.readAllBytes(child))))
            {
            SimplePofContext context = new SimplePofContext();
            for (Class<?> fixture : List.of(PortableBase.class, Middle.class, Bottom.class))
                {
                Class<?> type = types.findClass(fixture.getName());
                int id = fixture.getAnnotation(PortableType.class).id();
                context.registerUserType(id, type, new PortableTypeSerializer(id, type));
                }
            Class<?> type = types.loadClass(Bottom.class.getName());
            Object value = type.getConstructor().newInstance();
            type.getField("middle").setInt(value, 42);
            Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(value, context), context);
            assertEquals(42, type.getField("middle").getInt(copy));
            }
        }

    @Test
    public void shouldRejectWritesThroughAnAliasPublishedByTheParent()
        {
        for (Class<?> child : List.of(RegistryChild.class, RegistryMethodChild.class, RegistryHelperChild.class))
            {
            DefaultsLoader loader = new DefaultsLoader(RegistryParent.class, child);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> loader.loadClass(child.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("cannot verify initializer field write to value"));
            }
        }

    @Test
    public void shouldCheckOverridesOnlyOnExecutedInitializerPaths() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, ConditionalCall.class, ConditionalLeaf.class);
        SimplePofContext context = loader.context();
        Class<?> leaf = loader.loadClass(ConditionalLeaf.class.getName());
        Object original = leaf.getConstructor().newInstance();
        leaf.getField("baseAmount").set(original, BigDecimal.valueOf(42));
        Binary wire = ExternalizableHelper.toBinary(original, context);
        Object copy = ExternalizableHelper.fromBinary(wire, context);
        assertEquals(BigDecimal.valueOf(42), leaf.getField("baseAmount").get(copy));
        for (String flag : List.of("direct", "nested", "fromInterface"))
            {
            leaf.getField(flag).setBoolean(null, true);
            Exception failure = assertThrows(Exception.class, () -> ExternalizableHelper.fromBinary(wire, context));
            Throwable cause = failure;
            while (cause.getCause() != null)
                {
                cause = cause.getCause();
                }
            assertTrue(cause.toString(), cause.getMessage().contains("unchecked override of change"));
            assertEquals(0, leaf.getField("calls").getInt(null));
            leaf.getField(flag).setBoolean(null, false);
            }
        }

    @Test
    public void shouldUsePackageAccessToIdentifyInitializerOverrides() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, PackageMiddle.class, PackageLeaf.class);
        SimplePofContext context = loader.context();
        Class<?> child = loader.loadClass(PackageLeaf.class.getName());
        Object original = child.getConstructor().newInstance();
        child.getField("baseAmount").set(original, BigDecimal.valueOf(42));
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertEquals(7, child.getField("marker").getInt(copy));
        assertEquals(11, child.getMethod("initial").invoke(copy));
        assertEquals(BigDecimal.valueOf(42), child.getField("baseAmount").get(copy));
        }

    @Test
    public void shouldAllowVerifiedReadOnlyCallsOnRestoredFields() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(TextParent.class, TextChild.class);
        SimplePofContext context = loader.context();
        Class<?> child = loader.loadClass(TextChild.class.getName());
        Object original = child.getConstructor().newInstance();
        child.getField("label").set(original, "wire value");
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertEquals("wire value", child.getField("label").get(copy));
        assertEquals(10, child.getField("length").getInt(copy));
        }

    @Test
    public void shouldAcceptAnExternalParentsInterfaceWriter() throws Exception
        {
        assertExternalWriter(TraitParent.class, TraitChild.class);
        }

    @Test
    public void shouldUseInterfaceWriterDespitePrivateAncestorMethod() throws Exception
        {
        assertExternalWriter(PrivateWriterParent.class, PrivateWriterChild.class);
        }

    private void assertExternalWriter(Class<?> parent, Class<?> child) throws Exception
        {
        DefaultsLoader schema = new DefaultsLoader(parent, child);
        Path classes = temporaryFolder.newFolder().toPath();
        Path childFile = copyClass(classes, child);
        PortableTypeGenerator.instrumentClasses(classes.toFile(), schema.f_schema, false,
                new PortableTypeGenerator.NullLogger(), List.of(jarClass(parent).toFile(), jarClass(TraitWriter.class).toFile()));
        try (var loader = new PortableTypeGeneratorTest.ByteArrayClassLoader(Map.of(
                child.getName(), Files.readAllBytes(childFile))))
            {
            Class<?> type = loader.findClass(child.getName());
            SimplePofContext context = new SimplePofContext();
            for (Class<?> level : List.of(parent, type))
                {
                int id = level.getAnnotation(PortableType.class).id();
                context.registerUserType(id, (Class) level, new PortableTypeSerializer(id, level));
                }
            Object original = type.getConstructor().newInstance();
            type.getField("value").setInt(original, 42);
            Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
            assertEquals(42, type.getField("value").getInt(copy));
            }
        }

    @Test
    public void shouldReplayImplicitFieldsFollowedByAnInstanceBlock() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, BlockDefaults.class);
        Class<?> child = loader.loadClass(BlockDefaults.class.getName());
        Object copy = fromOldData(loader.context(), child, 2102, 2142);
        assertEquals(5, child.getField("one").getInt(copy));
        assertEquals(7, child.getField("two").getInt(copy));
        assertEquals(12, child.getField("three").getInt(copy));
        }

    @Test
    public void shouldRejectFinalWriterOnUnannotatedParent() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(FirstPortable.class);
        Path classes = temporaryFolder.newFolder().toPath();
        Path file = copyClass(classes, FirstPortable.class);
        byte[] original = Files.readAllBytes(file);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PortableTypeGenerator.instrumentClasses(classes.toFile(), loader.f_schema));
        assertTrue(failure.getMessage(), failure.getMessage().contains("final " + FinalWriter.class.getName() + ".writeExternal"));
        assertArrayEquals(original, Files.readAllBytes(file));
        }

    @Test
    public void shouldAllowImmutableFactoryAsCollectionConstructorInput() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, CollectionChild.class);
        Object copy = copyWithRestoredAmount(loader, CollectionChild.class);
        assertEquals(List.of("seed"), copy.getClass().getField("values").get(copy));
        }

    @Test
    public void shouldGuardDispatchWithoutResolvingUnrelatedPrivateSignatures() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, OptionalMiddle.class, OptionalLeaf.class)
            {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
                {
                if (name.equals(OptionalDependency.class.getName()))
                    {
                    throw new ClassNotFoundException(name);
                    }
                return super.loadClass(name, resolve);
                }
            };
        Object copy = copyWithRestoredAmount(loader, OptionalLeaf.class);
        assertEquals(7, copy.getClass().getField("marker").getInt(copy));
        }

    @Test
    public void shouldInspectAllocatedHelpersForPublishedAliases()
        {
        for (Class<?> child : List.of(WorkerChild.class, WorkerMethodChild.class))
            {
            DefaultsLoader loader = new DefaultsLoader(RegistryParent.class, child);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> loader.loadClass(child.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("cannot verify initializer field write to value"));
            }
        }

    @Test
    public void shouldFindFinalMethodBeyondPrivateDeclaration()
        {
        DefaultsLoader loader = new DefaultsLoader(ShadowChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(ShadowChild.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("final " + PackageFinalGrand.class.getName() + ".writeExternal"));
        }

    @Test
    public void shouldGuardOnlyExecutedCallsInForeignHelperWithPrivatePredicate() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, GatedChild.class, GatedLeaf.class);
        Object copy = copyWithRestoredAmount(loader, GatedLeaf.class);
        SimplePofContext context = loader.context();
        Binary binary = ExternalizableHelper.toBinary(copy, context);
        try
            {
            GateSwitch.enabled = true;
            Exception failure = assertThrows(Exception.class, () -> ExternalizableHelper.fromBinary(binary, context));
            Throwable cause = failure;
            while (cause.getCause() != null)
                {
                cause = cause.getCause();
                }
            assertTrue(cause.toString(), cause.getMessage().contains("unchecked override of change"));
            assertEquals(0, copy.getClass().getField("calls").getInt(null));
            }
        finally
            {
            GateSwitch.enabled = false;
            }
        }

    @Test
    public void shouldGuardMethodsWithInaccessibleSignatureTypes() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, TokenChild.class, TokenLeaf.class);
        Object copy = copyWithRestoredAmount(loader, TokenLeaf.class);
        assertFalse(copy.getClass().getField("present").getBoolean(copy));
        }

    @Test
    public void shouldCloneRestoredArraysInInitializer() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(ArrayParent.class, ArrayChild.class);
        Class<?> type = loader.loadClass(ArrayChild.class.getName());
        Object original = type.getConstructor().newInstance();
        type.getField("bytes").set(original, new byte[]{3, 4});
        type.getField("labels").set(original, new String[]{"wire"});
        SimplePofContext context = loader.context();
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertArrayEquals(new byte[]{3, 4}, (byte[]) type.getField("snapshot").get(copy));
        assertArrayEquals(new String[]{"wire"}, (String[]) type.getField("strings").get(copy));
        assertNotSame(type.getField("bytes").get(copy), type.getField("snapshot").get(copy));
        assertNotSame(type.getField("labels").get(copy), type.getField("strings").get(copy));
        }

    @Test
    public void shouldCheckCallbacksIntoApplicationObjectsFromCollections()
        {
        for (Class<?> type : List.of(CallbackKeyChild.class, CallbackCollectionChild.class))
            {
            DefaultsLoader loader = new DefaultsLoader(RegistryParent.class, type);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> loader.loadClass(type.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("cannot verify initializer callbacks in java.util."));
            }
        }

    @Test
    public void shouldRejectAnUnverifiedReflectiveInitializer()
        {
        DefaultsLoader loader = new DefaultsLoader(RegistryParent.class, ReflectiveWorkerChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> loader.loadClass(ReflectiveWorkerChild.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("Cannot generate PofReader constructor"));
        }

    @Test
    public void shouldInspectFirstUseOfAnApplicationClassDuringReplay()
        {
        for (Class<?> type : List.of(ColdAllocationChild.class, ColdFieldChild.class, ColdCallChild.class))
            {
            DefaultsLoader loader = new DefaultsLoader(RegistryParent.class, type);
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> loader.loadClass(type.getName()));
            assertTrue(error.getMessage(), error.getMessage().contains("cannot verify initializer field write to value"));
            }
        }

    @Test
    public void shouldKeepIndependentAllocationsAcrossBranches() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, BranchChild.class);
        for (boolean first : List.of(false, true))
            {
            loader.loadClass(BranchChild.class.getName()).getField("first").setBoolean(null, first);
            Object copy = copyWithRestoredAmount(loader, BranchChild.class);
            Holder holder = (Holder) copy.getClass().getField("holder").get(copy);
            assertEquals(first ? Holder.class : OtherHolder.class, holder.getClass());
            assertEquals(7, holder.value);
            }
        }

    @Test
    public void shouldInspectTheConcreteArgumentOfAStaticHelper() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, TaskChild.class);
        Object copy = copyWithRestoredAmount(loader, TaskChild.class);
        assertEquals(7, copy.getClass().getField("marker").getInt(copy));
        DefaultsLoader unsafe = new DefaultsLoader(RegistryParent.class, UnsafeTaskChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> unsafe.loadClass(UnsafeTaskChild.class.getName()));
        assertTrue(error.getMessage(), error.getMessage().contains("cannot verify initializer field write to value"));
        }

    @Test
    public void shouldInvokeForeignHelpersWithHiddenCatchAndReturnTypes() throws Exception
        {
        for (Class<?> type : List.of(RecoveryChild.class, PrivateTokenChild.class))
            {
            Object copy = copyWithRestoredAmount(new DefaultsLoader(PortableBase.class, type), type);
            assertEquals(7, copy.getClass().getField("marker").getInt(copy));
            }
        }

    @Test
    public void shouldCheckDispatchBeforeCallingAnOpaqueForeignHelper() throws Exception
        {
        DefaultsLoader loader = new DefaultsLoader(PortableBase.class, RecoveryChild.class, RecoveryOverride.class);
        Class<?> leaf = loader.loadClass(RecoveryOverride.class.getName());
        Object original = leaf.getConstructor().newInstance();
        SimplePofContext context = loader.context();
        Binary wire = ExternalizableHelper.toBinary(original, context);
        leaf.getField("calls").setInt(null, 0);
        Exception failure = assertThrows(Exception.class, () -> ExternalizableHelper.fromBinary(wire, context));
        Throwable cause = failure;
        while (cause.getCause() != null) { cause = cause.getCause(); }
        assertTrue(cause.toString(), cause.getMessage().contains("unchecked override of read"));
        assertEquals(0, leaf.getField("calls").getInt(null));
        }

    @Test
    public void shouldRespectPermittedImplementorsOfExternalWriter() throws Exception
        {
        DefaultsLoader schema = new DefaultsLoader(SealedWriterParent.class, SealedWriterChild.class);
        Path classes = temporaryFolder.newFolder().toPath();
        copyClass(classes, SealedWriterChild.class);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                PortableTypeGenerator.instrumentClasses(classes.toFile(), schema.f_schema, false,
                        new PortableTypeGenerator.NullLogger(), List.of(jarClass(SealedWriterParent.class).toFile(),
                                jarClass(SealedWriter.class).toFile())));
        assertTrue(error.getMessage(), error.getMessage().contains("no accessible permitted superinterface for writeExternal"));
        }

    @Test
    public void shouldReplayPublicCallsInAnExportedModulePackage() throws Exception
        {
        Path source = temporaryFolder.newFolder().toPath();
        Path module = temporaryFolder.newFolder().toPath();
        Path classes = temporaryFolder.newFolder().toPath();
        Path api = Files.createDirectories(source.resolve("api"));
        Files.writeString(source.resolve("module-info.java"), "module initializer.test { exports api; }");
        Files.writeString(api.resolve("Calculator.java"), """
                package api;
                public interface Calculator {
                    private int magnitude(int number) { return Math.abs(number); }
                    default int calculate() { return Math.max(0, magnitude(read())); }
                    int read();
                }
                """);
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, "-d", module.toString(), source.resolve("module-info.java").toString(),
                api.resolve("Calculator.java").toString()));
        Path app = Files.createDirectories(source.resolve("app"));
        Files.writeString(app.resolve("Parent.java"), """
                package app;
                import com.tangosol.io.pof.schema.annotation.*;
                @PortableType(id=501) public class Parent { @Portable public int value; }
                """);
        Files.writeString(app.resolve("Child.java"), """
                package app;
                import com.tangosol.io.pof.schema.annotation.*;
                @PortableType(id=502) public class Child extends Parent implements api.Calculator {
                    public transient int marker = calculate();
                    public int read() { return -7; }
                }
                """);
        Files.writeString(app.resolve("Leaf.java"), """
                package app;
                import com.tangosol.io.pof.schema.annotation.*;
                @PortableType(id=503) public class Leaf extends Child {}
                """);
        String core = Path.of(PortableType.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertEquals(0, compiler.run(null, null, null, "-g", "-classpath", core + File.pathSeparator + module,
                "-d", classes.toString(), app.resolve("Parent.java").toString(), app.resolve("Child.java").toString(), app.resolve("Leaf.java").toString()));
        Schema schema = new SchemaBuilder().addSchemaSource(new ClassFileSchemaSource()
                .withClassesFromDirectory(classes.toFile()).withMissingPropertiesAsObject()).build();
        PortableTypeGenerator.instrumentClasses(classes.toFile(), schema, false, new PortableTypeGenerator.NullLogger(),
                List.of(module.toFile()), List.of(source.toFile()));
        var boot = ModuleLayer.boot();
        var finder = java.lang.module.ModuleFinder.of(module);
        var config = boot.configuration().resolve(finder, java.lang.module.ModuleFinder.of(), Set.of("initializer.test"));
        var layer = boot.defineModulesWithOneLoader(config, getClass().getClassLoader());
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, layer.findLoader("initializer.test")))
            {
            Class<?> child = loader.loadClass("app.Child");
            SimplePofContext context = new SimplePofContext();
            context.registerUserType(501, (Class) child.getSuperclass(), new PortableTypeSerializer(501, child.getSuperclass()));
            context.registerUserType(502, (Class) child, new PortableTypeSerializer(502, child));
            Class<?> leaf = loader.loadClass("app.Leaf");
            context.registerUserType(503, (Class) leaf, new PortableTypeSerializer(503, leaf));
            for (Class<?> type : List.of(child, leaf))
                {
                Object original = type.getConstructor().newInstance();
                type.getField("value").setInt(original, 42);
                Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
                assertEquals(42, type.getField("value").getInt(copy));
                assertEquals(7, type.getField("marker").getInt(copy));
                }
            }
        }

    private Object copyWithRestoredAmount(DefaultsLoader loader, Class<?> fixture) throws Exception
        {
        Class<?> type = loader.loadClass(fixture.getName());
        Object original = type.getConstructor().newInstance();
        type.getField("baseAmount").set(original, BigDecimal.valueOf(42));
        SimplePofContext context = loader.context();
        Object copy = ExternalizableHelper.fromBinary(ExternalizableHelper.toBinary(original, context), context);
        assertEquals(BigDecimal.valueOf(42), type.getField("baseAmount").get(copy));
        return copy;
        }

    private byte[] instrumentRoot(DefaultsLoader loader, Class<?> type) throws IOException
        {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(classResource(type)))
            {
            PortableTypeGenerator gen = new PortableTypeGenerator(loader.f_schema, in);
            assertTrue(gen.instrumentClass());
            return gen.getClassBytes();
            }
        }

    private String classResource(Class<?> type)
        {
        return type.getName().replace('.', '/') + ".class";
        }

    private Path copyClass(Path directory, Class<?> type) throws IOException
        {
        String resource = classResource(type);
        Path file = directory.resolve(resource);
        Files.createDirectories(file.getParent());
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource))
            {
            Files.copy(in, file);
            }
        return file;
        }

    private Path jarClass(Class<?> type) throws IOException
        {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(classResource(type)))
            {
            return jarClass(type, in.readAllBytes());
            }
        }

    private Path jarClass(Class<?> type, byte[] bytes) throws IOException
        {
        Path jar = Files.createTempFile(temporaryFolder.getRoot().toPath(), "parent", ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar)))
            {
            out.putNextEntry(new JarEntry(classResource(type)));
            out.write(bytes);
            }
        return jar;
        }

    private void assertDefaults(Object value) throws Exception
        {
        Class<?> type = value.getClass();
        assertEquals(BigDecimal.ZERO, type.getField("amount").get(value));
        assertEquals(3, type.getField("retries").get(value));
        assertEquals(3, type.getField("originalRetries").get(value));
        assertEquals(true, type.getField("enabled").get(value));
        assertArrayEquals(new int[] {1, 2}, (int[]) type.getField("numbers").get(value));
        assertArrayEquals(new String[] {"seed"}, (String[]) type.getField("names").get(value));
        assertEquals(List.of("seed"), type.getField("tags").get(value));
        assertArrayEquals(new long[] {42L}, (long[]) type.getField("longs").get(value));
        }

    private Object fromOldData(SimplePofContext context, Class<?> type, int... ids)
        {
        SimplePofContext old = new SimplePofContext();
        old.registerUserType(type.getAnnotation(PortableType.class).id(), Object.class, new PofSerializer<>()
            {
            public void serialize(PofWriter writer, Object value) throws IOException
                {
                for (int id : ids)
                    {
                    PofWriter nested = writer.createNestedPofWriter(id, id);
                    nested.setVersionId(1);
                    nested.writeRemainder(null);
                    }
                writer.writeRemainder(null);
                }

            public Object deserialize(PofReader reader)
                {
                throw new UnsupportedOperationException();
                }
            });
        Binary binary = ExternalizableHelper.toBinary(new Object(), old);
        return ExternalizableHelper.fromBinary(binary, context);
        }

    private static class DefaultsLoader extends ClassLoader
        {
        DefaultsLoader(Class<?>... types)
            {
            this(false, types);
            }

        DefaultsLoader(boolean stripDebug, Class<?>... types)
            {
            super(PortableTypeDefaultsTest.class.getClassLoader());
            f_stripDebug = stripDebug;
            f_types = types;
            ClassFileSchemaSource source = new ClassFileSchemaSource();
            for (Class<?> type : types)
                {
                source.withClassFile(Paths.get(type.getName().replace('.', '/') + ".class"));
                }
            f_schema = new SchemaBuilder().addSchemaSource(source.withMissingPropertiesAsObject()).build();
            }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
            {
            for (Class<?> type : f_types)
                {
                if (type.getName().equals(name))
                    {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null)
                        {
                        try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class"))
                            {
                            byte[] original = in.readAllBytes();
                            if (f_stripDebug)
                                {
                                ClassWriter writer = new ClassWriter(0);
                                new ClassReader(original).accept(writer, ClassReader.SKIP_DEBUG);
                                original = writer.toByteArray();
                                }
                            PortableTypeGenerator generator = new PortableTypeGenerator(f_schema,
                                    original, 0, original.length, false, new PortableTypeGenerator.ConsoleLogger());
                            generator.setJavaSources(List.of(new File("src/test/java")));
                            generator.instrumentClass(candidate -> Arrays.stream(f_types)
                                    .anyMatch(planned -> planned.getName().equals(candidate)));
                            byte[] bytes = generator.getClassBytes();
                            loaded = defineClass(name, bytes, 0, bytes.length);
                            }
                        catch (IOException e)
                            {
                            throw new ClassNotFoundException(name, e);
                            }
                        }
                    if (resolve)
                        {
                        resolveClass(loaded);
                        }
                    return loaded;
                    }
                }
            return super.loadClass(name, resolve);
            }

        SimplePofContext context() throws ClassNotFoundException
            {
            SimplePofContext context = new SimplePofContext();
            for (Class<?> source : f_types)
                {
                Class<?> type = loadClass(source.getName());
                int id = type.getAnnotation(PortableType.class).id();
                context.registerUserType(id, type, new PortableTypeSerializer(id, type));
                }
            return context;
            }

        private final Class<?>[] f_types;
        private final Schema f_schema;
        private final boolean f_stripDebug;
        }

    @PortableType(id = 2100, version = 2)
    public static class OwnDefaults
        {
        @Portable(since = 2) public BigDecimal amount = BigDecimal.ZERO;
        @Portable(since = 2) public int retries = 3;
        @Portable(since = 2) public int originalRetries = retries;
        @Portable(since = 2) public boolean enabled = true;
        @Portable(since = 2) public int[] numbers = {1, 2};
        @PortableArray(since = 2) public String[] names = {"seed"};
        @PortableList(since = 2) public List<String> tags = new ArrayList<>(List.of("seed"));
        @PortableMap(since = 2) public Map<String, Integer> counts = Map.of("seed", 1);
        @Portable(since = 2) public long[] longs = {42L};
        public transient int initializations;

        public OwnDefaults()
            {
            this(0);
            }

        public OwnDefaults(int ignored)
            {
            ++initializations;
            }
        }

    public static class NonPortableBase
        {
        protected NonPortableBase()
            {
            baseValue = 42;
            }
        public final int baseValue;
        }

    @PortableType(id = 2101, version = 2)
    public static class SuperDefaults extends NonPortableBase
        {
        @Portable(since = 2) public final BigDecimal amount = BigDecimal.ZERO;
        @Portable(since = 2) public int retries = 3;
        @Portable(since = 2) public int originalRetries = retries;
        public transient int initializations = initialize();

        public SuperDefaults(int ignored)
            {
            }

        public int initialize()
            {
            return ++initializationCalls;
            }
        public static int initializationCalls;
        }

    @PortableType(id = 2102, version = 2)
    public static class PortableBase
        {
        @Portable(since = 2) public BigDecimal baseAmount = BigDecimal.TEN;
        public PortableBase()
            {
            }

        protected void setAmount(BigDecimal amount)
            {
            baseAmount = amount;
            }
        }

    @PortableType(id = 2103, version = 2)
    public static class PortableChild extends PortableBase
        {
        @Portable(since = 2) public BigDecimal amount = BigDecimal.ZERO;
        public transient int initializations = initialize();

        public PortableChild(String ignored)
            {
            }

        public int initialize()
            {
            return ++initializationCalls;
            }
        public static int initializationCalls;
        }

    @PortableType(id = 2104, version = 2)
    public static class ExplicitDefaults
        {
        @Portable(since = 2) public BigDecimal amount;
        public ExplicitDefaults(PofReader reader) throws IOException
            {
            PofReader nested = reader.createNestedPofReader(2104);
            amount = nested.version(2).readBigDecimal(0, BigDecimal.ONE);
            }
        }

    public static class ReaderBase
        {
        public ReaderBase(int value)
            {
            baseValue = value;
            }
        protected ReaderBase(PofReader reader)
            {
            baseValue = 17;
            }
        public final int baseValue;
        }

    @PortableType(id = 2105, version = 2)
    public static class ReaderChild extends ReaderBase
        {
        @Portable(since = 2) public BigDecimal amount = BigDecimal.ZERO;
        public ReaderChild(int value)
            {
            super(value);
            }
        }

    public static class InvalidBase
        {
        public InvalidBase(int value)
            {
            }
        }

    @PortableType(id = 2106, version = 2)
    public static class InvalidChild extends InvalidBase
        {
        @Portable(since = 2) public BigDecimal amount = BigDecimal.ZERO;
        public InvalidChild(int value)
            {
            super(value);
            }
        }

    @PortableType(id = 2107, version = 2)
    public static class ConditionalDefaults
        {
        @Portable(since = 2) public BigDecimal amount = System.nanoTime() != 0 ? BigDecimal.ZERO : BigDecimal.ONE;
        public ConditionalDefaults(int ignored)
            {
            }
        @Portable(since = 2) public int after = 5;
        }

    @PortableType(id = 2108, version = 2)
    public static class LocalDefaults
        {
        @Portable(since = 2) public int retries;
        {
        long seed = System.nanoTime();
        int value = seed == Long.MIN_VALUE ? 4 : 3;
        retries = value;
        }
        public LocalDefaults(long ignored, double ignoredToo)
            {
            }
        }

    @PortableType(id = 2109, version = 2)
    public static class PrivateDefaults
        {
        @Portable(since = 2) public BigDecimal amount;
        private PrivateDefaults()
            {
            amount = BigDecimal.ONE;
            }
        }

    public static class ArgumentBase
        {
        public ArgumentBase()
            {
            }
        protected ArgumentBase(ArgumentBase other)
            {
            }
        }

    @PortableType(id = 2110, version = 2)
    public static class ArgumentDefaults extends ArgumentBase
        {
        @Portable(since = 2) public BigDecimal amount = BigDecimal.ZERO;
        public ArgumentDefaults(int ignored)
            {
            super(new ArgumentBase());
            }
        }

    @PortableType(id = 2111, version = 2)
    public static class HandlerDefaults
        {
        @Portable(since = 2) public String name;
        {
        try
            {
            throw new IOException("default");
            }
        catch (IOException e)
            {
            name = e.getMessage();
            }
        }
        public HandlerDefaults(int ignored)
            {
            }
        }

    // keep the initializer and constructor on one source line to exercise the diagnostic
    @PortableType(id = 2112, version = 2)
    public static class SingleLineDefaults { @Portable(since = 2) public int count = 3; public SingleLineDefaults(int ignored) {} }

    @PortableType(id = 2113, version = 2)
    public static class BodyDefaults
        {
        @Portable(since = 2) public int count;
        public BodyDefaults(int ignored)
            {
            count = 99;
            }
        }

    @PortableType(id = 2114, version = 2)
    public static class ImplicitChild extends PortableBase
        {
        @Portable(since = 2) public int count = 7;
        @Portable(since = 2) public int next = count + 1;
        }

    @PortableType(id = 2115, version = 2)
    public static class TryBody
        {
        @Portable(since = 2) public int count = 7;

        public TryBody(String value)
            {
            try
                {
                count = Integer.parseInt(value);
                }
            catch (NumberFormatException e)
                {
                count = -1;
                }
            }
        }

    @PortableType(id = 2116, version = 2)
    public static class ImplicitBranch extends PortableBase
        {
        @Portable(since = 2) public int count;
        {
        if (baseAmount != null)
            {
            count = 9;
            }
        }
        }

    @PortableType(id = 2117)
    public static class InheritedWrite extends PortableBase
        {
        {
        baseAmount = BigDecimal.ONE;
        }
        }

    @PortableType(id = 2118)
    public static class ExplicitChild extends PortableBase
        {
        public static int registrations;

        // keep the final assignment and closing brace on the same source line
        public ExplicitChild()
            {
            registrations++;
            baseAmount = BigDecimal.ONE; }

        public ExplicitChild(BigDecimal value) { baseAmount = value; }
        }

    @PortableType(id = 2119)
    public static class SoleExplicitChild extends PortableBase
        {
        public static int registrations;

        public SoleExplicitChild()
            {
            registrations++;
            baseAmount = BigDecimal.ONE; }
        }

    @PortableType(id = 2120)
    public static class ReaderOnlyParent
        {
        public ReaderOnlyParent() {}
        protected ReaderOnlyParent(PofReader reader) {}
        }

    @PortableType(id = 2121)
    public static class ReaderOnlyChild extends ReaderOnlyParent
        {
        }

    @PortableType(id = 2122)
    public static class OwnReaderChild extends ReaderOnlyParent
        {
        public OwnReaderChild(PofReader reader) { super(reader); }
        }

    @PortableType(id = 2123)
    public static class HelperWrite extends PortableBase
        {
        { initialize(); }

        private void initialize()
            {
            baseAmount = BigDecimal.ONE;
            }
        }

    @PortableType(id = 2124)
    public static class SetterWrite extends PortableBase
        {
        { setAmount(BigDecimal.ONE); }
        }

    @PortableType(id = 2125)
    public static class EscapingChild extends PortableBase
        {
        { Resetter.reset(this); }
        }

    public static class Resetter
        {
        public static void reset(PortableBase value)
            {
            value.baseAmount = BigDecimal.ONE;
            }
        }

    @PortableType(id = 2126)
    public static class VirtualChild extends PortableBase
        {
        { initialize(); }
        protected void initialize() {}
        }

    @PortableType(id = 2127)
    public static class OverridingLeaf extends VirtualChild
        {
        public static int calls;

        @Override
        protected void initialize()
            {
            calls++;
            baseAmount = BigDecimal.ONE;
            }
        }

    @PortableType(id = 2128, version = 2)
    public static class OtherChild extends PortableBase
        {
        public transient PortableBase other = new PortableBase();
        { other.baseAmount = BigDecimal.ONE; }
        public OtherChild() {}
        }

    public interface DefaultCount
        {
        default int initialCount() { return 7; }
        }

    @PortableType(id = 2129, version = 2)
    public static class InterfaceChild extends PortableBase implements DefaultCount
        {
        @Portable(since = 2) public int count = initialCount();
        }

    @PortableType(id = 2130, version = 2)
    public static class SharedLine extends PortableBase
        {
        @Portable(since = 2) public int first = 5;
        // keep the second initializer on the line that starts the constructor
        @Portable(since = 2) public int second = 7; public SharedLine() {
            }
        }

    @PortableType(id = 2131)
    public static class Middle extends PortableBase
        {
        @Portable public int middle;
        public Middle() {}
        public Middle(PofReader reader) throws IOException
            {
            middle = reader.createNestedPofReader(2131).readInt(0);
            }
        }

    @PortableType(id = 2132)
    public static class Bottom extends Middle {}

    @PortableType(id = 2133)
    public static class RegistryParent
        {
        @Portable public int value;
        public static RegistryParent current;
        public RegistryParent() { current = this; }
        public static RegistryParent current() { return current; }
        public static void reset() { current.value = 9; }
        }

    @PortableType(id = 2134)
    public static class RegistryChild extends RegistryParent
        {
        { current.value = 9; }
        }

    @PortableType(id = 2144)
    public static class RegistryMethodChild extends RegistryParent
        {
        { current().value = 9; }
        }

    @PortableType(id = 2146)
    public static class RegistryHelperChild extends RegistryParent
        {
        { reset(); }
        }

    public interface ConditionalDefault
        {
        default void fromDefault()
            {
            if (enabledDefault()) { change(); }
            }
        boolean enabledDefault();
        void change();
        }

    @PortableType(id = 2135)
    public static class ConditionalCall extends PortableBase implements ConditionalDefault
        {
        public static boolean direct;
        public static boolean nested;
        public static boolean fromInterface;
        {
        if (direct) { change(); }
        helper();
        fromDefault();
        }
        private void helper() { if (nested) { change(); } }
        public final boolean enabledDefault() { return fromInterface; }
        public void change() {}
        }

    @PortableType(id = 2136)
    public static class ConditionalLeaf extends ConditionalCall
        {
        public static int calls;
        @Override public void change() { calls++; baseAmount = BigDecimal.ONE; }
        }

    @PortableType(id = 2137)
    public static class PackageMiddle extends PortableBase
        {
        public transient int marker = initial();
        int initial() { return 7; }
        }

    @PortableType(id = 2138)
    public static class TextParent
        {
        @Portable public String label = "abc";
        }

    @PortableType(id = 2139)
    public static class TextChild extends TextParent
        {
        public transient int length = label.length();
        }

    public interface TraitWriter extends EvolvableObject
        {
        int amount();

        @Override
        default void writeExternal(PofWriter out) throws IOException
            {
            out.writeInt(0, amount());
            }
        }

    @PortableType(id = 2140)
    public static class TraitParent implements TraitWriter
        {
        @Portable public int value;
        private final transient EvolvableHolder holder = new EvolvableHolder();
        public TraitParent() {}
        public TraitParent(PofReader reader) throws IOException
            {
            value = reader.createNestedPofReader(2140).readInt(0);
            }
        public int amount() { return value; }
        public EvolvableHolder getEvolvableHolder() { return holder; }
        public Evolvable getEvolvable(int id) { return holder.get(id); }
        }

    @PortableType(id = 2141)
    public static class TraitChild extends TraitParent {}

    @PortableType(id = 2142, version = 2)
    public static class BlockDefaults extends PortableBase
        {
        @Portable(since = 2) public int one = 5;
        @Portable(since = 2) public int two = 7;
        public transient int three;
        { three = one + two; }
        }

    public static class FinalWriter
        {
        public final void writeExternal(PofWriter out) throws IOException { out.writeInt(0, 7); }
        }

    @PortableType(id = 2143)
    public static class FirstPortable extends FinalWriter
        {
        @Portable public int value;
        }

    @PortableType(id = 2150)
    public static class CollectionChild extends PortableBase
        {
        public transient List<String> values = new ArrayList<>(List.of("seed"));
        }

    public static class OptionalDependency {}

    @PortableType(id = 2151)
    public static class OptionalMiddle extends PortableBase
        {
        public transient int marker = read();
        protected int read() { return 7; }
        private OptionalDependency unrelated() { return null; }
        }

    @PortableType(id = 2152)
    public static class OptionalLeaf extends OptionalMiddle
        {
        private OptionalDependency unrelatedLeafSignature() { return null; }
        }

    public static class Worker
        {
        public Worker() { RegistryParent.current.value = 9; }
        }

    @PortableType(id = 2153)
    public static class WorkerChild extends RegistryParent
        {
        public transient Worker worker = new Worker();
        }

    public static class WorkerBase
        {
        public void run() {}
        }

    public static class WorkerImpl extends WorkerBase
        {
        @Override public void run() { RegistryParent.current.value = 9; }
        }

    @PortableType(id = 2154)
    public static class WorkerMethodChild extends RegistryParent
        {
        { WorkerBase worker = new WorkerImpl(); worker.run(); }
        }

    public static class PackageFinalGrand
        {
        final void writeExternal(PofWriter out) {}
        }

    @PortableType(id = 2155)
    public static class ShadowChild extends PackageLeaf.Shadow {}

    public static class GateSwitch
        {
        private static boolean enabled;
        }

    public interface PrivateGate
        {
        private boolean enabled() { return GateSwitch.enabled; }
        default void apply() { if (enabled()) { change(); } }
        void change();
        }

    @PortableType(id = 2156)
    public static class GatedChild extends PortableBase implements PrivateGate
        {
        { apply(); }
        public void change() {}
        }

    @PortableType(id = 2157)
    public static class GatedLeaf extends GatedChild
        {
        public static int calls;
        @Override public void change() { ++calls; baseAmount = BigDecimal.ONE; }
        }

    @PortableType(id = 2158)
    public static class TokenChild extends PortableBase implements PackageLeaf.TokenApi
        {
        public transient boolean present = hasToken();
        }

    @PortableType(id = 2159)
    public static class TokenLeaf extends TokenChild {}

    public static class PrivateWriter
        {
        private void writeExternal(PofWriter out) {}
        }

    @PortableType(id = 2160)
    public static class PrivateWriterParent extends PrivateWriter implements TraitWriter
        {
        @Portable public int value;
        private final transient EvolvableHolder holder = new EvolvableHolder();
        public PrivateWriterParent() {}
        public PrivateWriterParent(PofReader reader) throws IOException { value = reader.createNestedPofReader(2160).readInt(0); }
        public int amount() { return value; }
        public EvolvableHolder getEvolvableHolder() { return holder; }
        public Evolvable getEvolvable(int id) { return holder.get(id); }
        }

    @PortableType(id = 2161)
    public static class PrivateWriterChild extends PrivateWriterParent {}

    public static class RegistryKey
        {
        public int hashCode() { RegistryParent.current.value = 9; return 1; }
        }

    public static class RegistryCollection extends java.util.AbstractCollection<String>
        {
        public Object[] toArray() { RegistryParent.current.value = 9; return new Object[0]; }
        public java.util.Iterator<String> iterator() { return java.util.Collections.emptyIterator(); }
        public int size() { return 0; }
        }

    @PortableType(id = 2164)
    public static class CallbackKeyChild extends RegistryParent
        {
        public transient Set<RegistryKey> keys = new java.util.HashSet<>(List.of(new RegistryKey()));
        }

    @PortableType(id = 2165)
    public static class CallbackCollectionChild extends RegistryParent
        {
        public transient List<String> items = new ArrayList<>(new RegistryCollection());
        }

    @PortableType(id = 2174)
    public static class ReflectiveWorkerChild extends RegistryParent
        {
        public transient Object worker = createWorker();

        @SuppressWarnings("deprecation")
        private Object createWorker()
            {
            try { return Worker.class.newInstance(); }
            catch (ReflectiveOperationException e) { return null; }
            }
        }

    public static class ColdWorker
        {
        static { RegistryParent.current.value = 9; }
        public static int marker;
        public static int read() { return marker; }
        }

    @PortableType(id = 2175)
    public static class ColdAllocationChild extends RegistryParent
        {
        public transient ColdWorker worker = new ColdWorker();
        }

    @PortableType(id = 2176)
    public static class ColdFieldChild extends RegistryParent
        {
        public transient int marker = ColdWorker.marker;
        }

    @PortableType(id = 2177)
    public static class ColdCallChild extends RegistryParent
        {
        public transient int marker = ColdWorker.read();
        }

    public static class Holder { public int value; }
    public static class OtherHolder extends Holder {}

    @PortableType(id = 2166)
    public static class BranchChild extends PortableBase
        {
        public static boolean first;
        public transient Holder holder;
        {
        Holder selected = first ? new Holder() : new OtherHolder();
        selected.value = 7;
        holder = selected;
        }
        }

    public interface Task { int run(); }
    public static class LocalTask implements Task { public int run() { return 7; } }
    public static class ResetTask implements Task { public int run() { RegistryParent.current.value = 9; return 0; } }
    public static int runTask(long delay, Task task) { return task.run(); }

    @PortableType(id = 2167)
    public static class TaskChild extends PortableBase
        {
        public transient int marker = runTask(0L, new LocalTask());
        }

    @PortableType(id = 2168)
    public static class UnsafeTaskChild extends RegistryParent
        {
        public transient int marker = runTask(0L, new ResetTask());
        }

    @PortableType(id = 2169)
    public static class RecoveryChild extends PortableBase implements PackageLeaf.Recovery
        {
        public transient int marker = calculate();
        public int read() { return 7; }
        }

    @PortableType(id = 2173)
    public static class RecoveryOverride extends RecoveryChild
        {
        public static int calls;
        @Override public int read() { return ++calls; }
        }

    @PortableType(id = 2170)
    public static class PrivateTokenChild extends PortableBase implements PackageLeaf.PrivateTokenApi
        {
        public transient int marker = marker();
        public int read() { return 7; }
        }

    public sealed interface SealedWriter extends TraitWriter permits SealedWriterParent
        {
        default void writeExternal(PofWriter out) throws IOException { out.writeInt(0, amount()); }
        }

    @PortableType(id = 2171)
    public static non-sealed class SealedWriterParent extends PrivateWriter implements SealedWriter
        {
        @Portable public int value;
        private transient EvolvableHolder holder = new EvolvableHolder();
        public SealedWriterParent() {}
        public SealedWriterParent(PofReader reader) throws IOException { value = reader.createNestedPofReader(2171).readInt(0); }
        public int amount() { return value; }
        public EvolvableHolder getEvolvableHolder() { return holder; }
        public Evolvable getEvolvable(int id) { return holder.get(id); }
        }

    @PortableType(id = 2172)
    public static class SealedWriterChild extends SealedWriterParent {}

    @PortableType(id = 2162)
    public static class ArrayParent
        {
        @Portable public byte[] bytes = {1};
        @PortableArray public String[] labels = {"initial"};
        }

    @PortableType(id = 2163)
    public static class ArrayChild extends ArrayParent
        {
        public transient byte[] snapshot = bytes.clone();
        public transient String[] strings = labels.clone();
        }
    }
