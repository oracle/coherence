/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof.generator;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Tracks the initializer receiver and references obtained from its fields.
 * Only stores through the receiver itself can modify its own fields. Passing
 * either reference into an uninspected call could mutate restored state.
 */
class InitializerAnalyzer extends Analyzer<BasicValue>
    {
    InitializerAnalyzer(ClassNode child, MethodNode method, Invocation invocation)
        {
        super(new ReceiverInterpreter(method, invocation));
        f_child = child;
        f_firstField = method.maxLocals;
        for (FieldNode field : child.fields)
            {
            int sort = Type.getType(field.desc).getSort();
            if ((field.access & Opcodes.ACC_STATIC) == 0 && (sort == Type.OBJECT || sort == Type.ARRAY))
                {
                f_fields.put(field.name + field.desc, f_firstField + f_fields.size());
                }
            }
        }

    record Invocation(BasicValue receiver, List<BasicValue> arguments) {}

    void check(AbstractInsnNode insn, Frame<BasicValue> frame, BiConsumer<MethodInsnNode, Invocation> inspect,
               Predicate<MethodInsnNode> readOnly)
        {
        if (frame == null || insn.getOpcode() < 0)
            {
            return;
            }
        int op = insn.getOpcode();
        int top = frame.getStackSize() - 1;
        if (op == Opcodes.PUTFIELD)
            {
            FieldInsnNode field = (FieldInsnNode) insn;
            BasicValue receiver = frame.getStack(top - 1);
            if (receiver == SELF && !(f_child.name.equals(field.owner) && f_child.fields.stream()
                    .anyMatch(f -> f.name.equals(field.name) && f.desc.equals(field.desc))))
                {
                throw new IllegalArgumentException("instance initializer writes inherited field " + field.name);
                }
            if (receiver != SELF && (!independent(receiver) || related(frame.getStack(top))))
                {
                throw new IllegalArgumentException("cannot verify initializer field write to " + field.name);
                }
            }
        else if (op == Opcodes.PUTSTATIC && related(frame.getStack(top))
                || op >= Opcodes.IASTORE && op <= Opcodes.SASTORE
                        && (!independent(frame.getStack(top - 2)) || related(frame.getStack(top))))
            {
            throw new IllegalArgumentException("instance initializer exposes or modifies restored state");
            }
        else if (insn instanceof MethodInsnNode || insn instanceof InvokeDynamicInsnNode)
            {
            MethodInsnNode call = insn instanceof MethodInsnNode method ? method : null;
            if (insn instanceof InvokeDynamicInsnNode dynamic
                    && !dynamic.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")
                    && !dynamic.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory"))
                {
                throw new IllegalArgumentException("cannot verify initializer bootstrap " + dynamic.bsm.getOwner());
                }
            String desc = call == null ? ((InvokeDynamicInsnNode) insn).desc : call.desc;
            int receiver = top - Type.getArgumentCount(desc);
            List<BasicValue> arguments = new ArrayList<>(top - receiver);
            for (int i = receiver + 1; i <= top; i++)
                {
                BasicValue argument = frame.getStack(i);
                arguments.add(argument);
                }
            BasicValue value = op == Opcodes.INVOKESTATIC || call == null ? null : frame.getStack(receiver);
            Invocation invocation = new Invocation(value, List.copyOf(arguments));
            if (value == SELF)
                {
                inspect.accept(call, invocation);
                }
            for (BasicValue argument : arguments)
                {
                if (related(argument) || argument == UNKNOWN || call == null && !callbackFree(argument))
                    {
                    throw new IllegalArgumentException("instance initializer passes restored state to "
                            + (call == null ? "invokedynamic" : call.name));
                    }
                }
            if (call != null && value != SELF)
                {
                if (value == null || independent(value) || value == CONSTANT)
                    {
                    inspect.accept(call, invocation);
                    }
                else if (!readOnly.test(call))
                    {
                    throw new IllegalArgumentException("cannot verify initializer call on restored state: " + call.name);
                    }
                }
            }
        }

    @Override
    protected Frame<BasicValue> newFrame(int locals, int stack)
        {
        return new ReceiverFrame(locals, stack);
        }

    @Override
    protected Frame<BasicValue> newFrame(Frame<? extends BasicValue> source)
        {
        return new ReceiverFrame(source);
        }

    // The extra locals carry field provenance through ASM's ordinary branch and handler merges.
    private class ReceiverFrame extends Frame<BasicValue>
        {
        ReceiverFrame(int locals, int stack)
            {
            super(locals + f_fields.size(), stack);
            forgetFields();
            }

        ReceiverFrame(Frame<? extends BasicValue> source)
            {
            super(source);
            }

        void forgetFields()
            {
            for (int i = f_firstField; i < getLocals(); i++)
                {
                setLocal(i, RELATED);
                }
            }

        @Override
        public void execute(AbstractInsnNode insn, Interpreter<BasicValue> interpreter) throws AnalyzerException
            {
            int op = insn.getOpcode();
            if (insn instanceof FieldInsnNode field && f_child.name.equals(field.owner)
                    && (op == Opcodes.GETFIELD || op == Opcodes.PUTFIELD))
                {
                Integer slot = f_fields.get(field.name + field.desc);
                int top = getStackSize() - 1;
                if (slot != null && getStack(op == Opcodes.PUTFIELD ? top - 1 : top) == SELF)
                    {
                    BasicValue value = op == Opcodes.PUTFIELD ? getStack(top) : getLocal(slot);
                    super.execute(insn, interpreter);
                    if (op == Opcodes.PUTFIELD)
                        {
                        setLocal(slot, value);
                        }
                    else
                        {
                        setStack(getStackSize() - 1, value);
                        }
                    return;
                    }
                }
            if (insn instanceof MethodInsnNode || insn instanceof InvokeDynamicInsnNode)
                {
                String desc = insn instanceof MethodInsnNode m ? m.desc : ((InvokeDynamicInsnNode) insn).desc;
                int start = getStackSize() - Type.getArgumentCount(desc);
                if (op != Opcodes.INVOKESTATIC && op != Opcodes.INVOKEDYNAMIC)
                    {
                    start--;
                    }
                for (int i = start; i < getStackSize(); i++)
                    {
                    if (related(getStack(i)))
                        {
                        forgetFields();
                        break;
                        }
                    }
                }
            super.execute(insn, interpreter);
            }
        }

    private static class ReceiverInterpreter extends BasicInterpreter
        {
        ReceiverInterpreter(MethodNode method, Invocation invocation)
            {
            super(Opcodes.ASM9);
            int slot = 0;
            if ((method.access & Opcodes.ACC_STATIC) == 0)
                {
                parameters.put(slot++, invocation.receiver());
                }
            Type[] types = Type.getArgumentTypes(method.desc);
            for (int i = 0; i < invocation.arguments().size(); i++)
                {
                parameters.put(slot, invocation.arguments().get(i));
                slot += types[i].getSize();
                }
            }

        @Override
        public BasicValue newParameterValue(boolean instance, int local, Type type)
            {
            // Constructor arguments are outside the replay fragment. Helper arguments retain the caller's provenance.
            return parameters.getOrDefault(local, super.newParameterValue(instance, local, type));
            }

        @Override
        public BasicValue newOperation(AbstractInsnNode insn) throws AnalyzerException
            {
            BasicValue value = super.newOperation(insn);
            if (insn.getOpcode() == Opcodes.ACONST_NULL || insn instanceof LdcInsnNode ldc
                    && (ldc.cst instanceof String || ldc.cst instanceof Type))
                {
                return CONSTANT;
                }
            if (insn.getOpcode() == Opcodes.NEW)
                {
                return new Allocation(Type.getObjectType(((TypeInsnNode) insn).desc));
                }
            if (insn.getOpcode() == Opcodes.GETSTATIC && value.isReference())
                {
                return UNKNOWN;
                }
            return value;
            }

        @Override
        public BasicValue unaryOperation(AbstractInsnNode insn, BasicValue input) throws AnalyzerException
            {
            BasicValue result = super.unaryOperation(insn, input);
            if (result != null && result.isReference())
                {
                return switch (insn.getOpcode())
                    {
                    case Opcodes.CHECKCAST -> input;
                    case Opcodes.GETFIELD -> related(input) ? RELATED : UNKNOWN;
                    case Opcodes.ANEWARRAY, Opcodes.NEWARRAY -> FRESH;
                    default -> result;
                    };
                }
            return result;
            }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue left, BasicValue right) throws AnalyzerException
            {
            return insn.getOpcode() == Opcodes.AALOAD ? (related(left) ? RELATED : UNKNOWN)
                    : super.binaryOperation(insn, left, right);
            }

        @Override
        public BasicValue naryOperation(AbstractInsnNode insn, List<? extends BasicValue> inputs) throws AnalyzerException
            {
            BasicValue result = super.naryOperation(insn, inputs);
            if (result == null || !result.isReference())
                {
                return result;
                }
            if (insn.getOpcode() == Opcodes.MULTIANEWARRAY)
                {
                return FRESH;
                }
            if (insn instanceof MethodInsnNode call)
                {
                // of() factories retain only their checked arguments and return an immutable container.
                if (call.getOpcode() == Opcodes.INVOKESTATIC && call.name.equals("of")
                        && (call.owner.equals("java/util/List") || call.owner.equals("java/util/Set")
                            || call.owner.equals("java/util/Map")))
                    {
                    return inputs.stream().allMatch(InitializerAnalyzer::callbackFree) ? CONSTANT : CONTAINER;
                    }
                if (call.getOpcode() == Opcodes.INVOKESTATIC && call.name.equals("valueOf")
                        && BOXES.contains(call.owner) && inputs.stream().allMatch(InitializerAnalyzer::callbackFree))
                    {
                    return CONSTANT;
                    }
                if (isArrayClone(call) && Type.getType(call.owner).getDimensions() == 1
                        && Type.getType(call.owner).getElementType().getSort() != Type.OBJECT)
                    {
                    return FRESH;
                    }
                }
            return inputs.stream().anyMatch(InitializerAnalyzer::related) ? RELATED : UNKNOWN;
            }

        @Override
        public BasicValue merge(BasicValue left, BasicValue right)
            {
            if (left == right || left instanceof Allocation && right instanceof Allocation && left.equals(right))
                {
                return left;
                }
            if (left instanceof Allocation first && right instanceof Allocation second)
                {
                Set<Type> types = new HashSet<>(first.types);
                types.addAll(second.types);
                return new Allocation(types);
                }
            if (independent(left) && independent(right))
                {
                return FRESH;
                }
            if (related(left) || related(right))
                {
                return RELATED;
                }
            return left.isReference() && right.isReference() ? UNKNOWN : super.merge(left, right);
            }

        private final Map<Integer, BasicValue> parameters = new HashMap<>();
        }

    static boolean isArrayClone(MethodInsnNode call)
        {
        return call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.owner.startsWith("[")
                && call.name.equals("clone") && call.desc.equals("()Ljava/lang/Object;");
        }

    static class Allocation extends BasicValue
        {
        Allocation(Type type)
            {
            this(Set.of(type));
            }

        private Allocation(Set<Type> types)
            {
            super(Type.getObjectType("initializer/Allocation"));
            this.types = Set.copyOf(types);
            }

        @Override
        public boolean equals(Object value)
            {
            return value instanceof Allocation other && types.equals(other.types);
            }

        @Override
        public int hashCode()
            {
            return types.hashCode();
            }

        final Set<Type> types;
        }

    static boolean callbackFree(BasicValue value)
        {
        return !value.isReference() || value == CONSTANT;
        }

    private static boolean independent(BasicValue value)
        {
        return value == FRESH || value instanceof Allocation;
        }

    private static boolean related(BasicValue value)
        {
        return value == SELF || value == RELATED;
        }

    // Only an allocation proves that a write receiver is distinct from this.
    private static final Set<String> BOXES = Set.of("java/lang/Boolean", "java/lang/Byte",
            "java/lang/Character", "java/lang/Short", "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double");
    private static final BasicValue CONTAINER = new BasicValue(Type.getObjectType("initializer/Container"));
    private static final BasicValue CONSTANT = new BasicValue(Type.getObjectType("initializer/Constant"));
    private static final BasicValue FRESH   = new BasicValue(Type.getObjectType("initializer/Fresh"));
    private static final BasicValue UNKNOWN = new BasicValue(Type.getObjectType("initializer/Unknown"));
    static final BasicValue SELF    = new BasicValue(Type.getObjectType("initializer/This"));
    private static final BasicValue RELATED = new BasicValue(Type.getObjectType("initializer/Related"));

    private final ClassNode f_child;
    private final int f_firstField;
    private final Map<String, Integer> f_fields = new HashMap<>();
    }
