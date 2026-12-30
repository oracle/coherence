/*
 * Copyright (c) 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.persistence.journal;

import java.io.DataOutput;
import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Test-only instrumentation of physical journal publication boundaries. No fault
 * controls are installed in the production artifact. A short write is simulated
 * by forwarding a prefix to the real file handle before terminating the JVM.
 *
 * @author Aleks Seovic  2026.12.28
 * @since 27.01
 */
public class JournalCrashAgent
    {
    public static void premain(String arguments, Instrumentation instrumentation)
        {
        instrumentation.addTransformer(new Transformer());
        }

    public static void arm(String point, long bytes, Path evidence)
        {
        s_remaining = bytes;
        s_evidence = evidence;
        s_point = point;
        }

    public static void hit(String point) throws IOException
        {
        if ("metadata-append-force-error".equals(s_point) && "metadata-append-force-before".equals(point))
            {
            Files.writeString(s_evidence, "force-error\n", java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
            throw new IOException("injected metadata force failure");
            }
        if (point.equals(s_point))
            {
            halt(point);
            }
        }

    public static void write(DataOutput output, byte[] bytes, int offset, int length) throws IOException
        {
        if ("compressed-prefix".equals(s_point) && length > 4 && bytes[offset + 4] == 4)
            {
            s_point = "append-prefix";
            }
        if ("append-prefix".equals(s_point))
            {
            int count = (int) Math.min(s_remaining, length);
            output.write(bytes, offset, count);
            s_remaining -= count;
            if (s_remaining == 0)
                {
                halt("append-prefix");
                }
            }
        else
            {
            output.write(bytes, offset, length);
            }
        }

    private static void halt(String point)
        {
        try
            {
            Files.writeString(s_evidence, point + "\n");
            String recording = System.getProperty("test.journal.crash.jfr");
            if (recording != null)
                {
                var recordings = jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings();
                if (recordings.size() != 1)
                    {
                    throw new IllegalStateException("expected one crash recording: " + recordings.size());
                    }
                recordings.get(0).stop();
                recordings.get(0).dump(Path.of(recording));
                }
            }
        catch (IOException e)
            {
            throw new IllegalStateException(e);
            }
        Runtime.getRuntime().halt(EXIT_CODE);
        }

    private static class Transformer implements ClassFileTransformer
        {
        @Override
        public byte[] transform(ClassLoader loader, String name, Class<?> redefined,
                ProtectionDomain domain, byte[] bytes)
            {
            if (name == null)
                {
                return null;
                }
            String simple = name.substring(name.lastIndexOf('/') + 1);
            if (!(name.startsWith("com/tangosol/io/journal2/")
                        && (simple.equals("PartitionJournal") || simple.equals("PartitionJournal$CrcDataOutput")
                            || simple.equals("JournalCompactor") || simple.equals("CheckpointFile")))
                    && !name.equals("com/tangosol/persistence/journal/JournalFormat"))
                {
                return null;
                }
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer)
                {
                @Override
                public MethodVisitor visitMethod(int access, String method, String descriptor,
                        String signature, String[] exceptions)
                    {
                    return new MethodVisitor(Opcodes.ASM9,
                            super.visitMethod(access, method, descriptor, signature, exceptions))
                        {
                        private void mark(String label)
                            {
                            super.visitLdcInsn(label);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, AGENT, "hit", "(Ljava/lang/String;)V", false);
                            }

                        @Override
                        public void visitCode()
                            {
                            super.visitCode();
                            if (simple.equals("PartitionJournal") && method.equals("forceRotate"))
                                {
                                mark("rotate-before");
                                }
                            }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String called, String desc, boolean itf)
                            {
                            if (simple.equals("JournalFormat") && called.equals("isWindows")
                                    && Boolean.getBoolean("test.journal.windows.metadata"))
                                {
                                super.visitInsn(Opcodes.ICONST_1);
                                return;
                                }
                            if (simple.startsWith("PartitionJournal") && owner.equals("java/io/DataOutput")
                                    && called.equals("write") && desc.equals("([BII)V"))
                                {
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, AGENT, "write",
                                        "(Ljava/io/DataOutput;[BII)V", false);
                                return;
                                }
                            String point = null;
                            if (simple.equals("JournalFormat"))
                                {
                                point = method.equals("appendRequirements")
                                        ? owner.equals("java/nio/channels/FileChannel") && called.equals("open") ? "metadata-append-open"
                                            : owner.equals("java/io/OutputStream") && called.equals("write") ? "metadata-append-write"
                                            : owner.equals("java/nio/channels/FileChannel") && called.equals("force") ? "metadata-append-force"
                                            : owner.equals("java/nio/channels/FileChannel") && called.equals("close") ? "metadata-append-close"
                                            : null
                                        : owner.equals("java/nio/file/Files") && called.equals("createTempFile") ? "metadata-temporary"
                                        : owner.equals("java/io/FileDescriptor") && called.equals("sync") ? "metadata-sync"
                                        : owner.equals("java/nio/file/Files") && called.equals("move") ? "metadata-publish"
                                        : owner.equals("java/nio/channels/FileChannel") && called.equals("force") ? "metadata-directory"
                                        : null;
                                }
                            else if (simple.equals("CheckpointFile"))
                                {
                                point = owner.equals("java/io/DataOutputStream") && called.equals("writeLong")
                                                && method.equals("write") ? "checkpoint-header"
                                        : owner.equals("java/io/FileDescriptor") && called.equals("sync") ? "checkpoint-sync"
                                        : called.equals("moveAtomically") ? "checkpoint-publish" : null;
                                }
                            else if (simple.equals("JournalCompactor"))
                                {
                                point = called.equals("append") ? "compaction-copy"
                                        : called.equals("discard") ? "compaction-discard"
                                        : called.equals("markEvacuating") ? "compaction-start" : null;
                                }
                            else if (simple.equals("PartitionJournal"))
                                {
                                point = called.equals("completeAppend") ? "append-index"
                                        : method.equals("forceRotate") && called.equals("seal") ? "rotate-seal"
                                        : method.equals("forceRotate") && called.equals("createAppendingFile") ? "rotate-create" : null;
                                }
                            if (point != null)
                                {
                                mark(point + "-before");
                                }
                            super.visitMethodInsn(opcode, owner, called, desc, itf);
                            if (point != null)
                                {
                                mark(point + "-after");
                                }
                            }
                        };
                    }
                }, 0);
            return writer.toByteArray();
            }
        }

    public static final int EXIT_CODE = 79;
    private static final String AGENT = JournalCrashAgent.class.getName().replace('.', '/');
    private static volatile String s_point;
    private static long s_remaining;
    private static Path s_evidence;
    }
