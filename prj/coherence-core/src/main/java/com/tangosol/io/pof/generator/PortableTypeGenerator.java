/*
 * Copyright (c) 2013, 2026, Oracle and/or its affiliates.
 *
 * Licensed under the Universal Permissive License v 1.0 as shown at
 * https://oss.oracle.com/licenses/upl.
 */
package com.tangosol.io.pof.generator;

import com.tangosol.internal.asm.ClassReaderInternal;

import com.tangosol.io.pof.RawDate;
import com.tangosol.io.pof.RawDateTime;
import com.tangosol.io.pof.RawDayTimeInterval;
import com.tangosol.io.pof.RawQuad;
import com.tangosol.io.pof.RawTime;
import com.tangosol.io.pof.RawTimeInterval;
import com.tangosol.io.pof.RawYearMonthInterval;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import com.oracle.coherence.common.schema.ClassFileSchemaSource;
import com.oracle.coherence.common.schema.Property;
import com.oracle.coherence.common.schema.Schema;
import com.oracle.coherence.common.schema.SchemaBuilder;
import com.oracle.coherence.common.schema.util.AsmUtils;

import com.tangosol.io.pof.DateMode;
import com.tangosol.io.pof.EvolvableObject;
import com.tangosol.io.pof.PofReader;
import com.tangosol.io.pof.PofWriter;
import com.tangosol.io.pof.PortableObject;

import com.tangosol.io.pof.schema.PofArray;
import com.tangosol.io.pof.schema.PofCollection;
import com.tangosol.io.pof.schema.PofDate;
import com.tangosol.io.pof.schema.PofMap;
import com.tangosol.io.pof.schema.PofProperty;
import com.tangosol.io.pof.schema.PofType;

import com.tangosol.io.pof.schema.annotation.PortableType;
import com.tangosol.io.pof.schema.annotation.internal.Instrumented;
import com.tangosol.io.pof.schema.annotation.internal.PofIndex;

import com.tangosol.util.Binary;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import java.math.BigDecimal;
import java.math.BigInteger;

import java.net.URL;
import java.net.URLClassLoader;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import static com.oracle.coherence.common.schema.ClassFileSchemaSource.Filters.hasAnnotation;

import static com.oracle.coherence.common.schema.util.AsmUtils.addAnnotation;
import static com.oracle.coherence.common.schema.util.AsmUtils.getAnnotation;
import static com.oracle.coherence.common.schema.util.AsmUtils.hasAnnotation;
import static com.oracle.coherence.common.schema.util.AsmUtils.internalName;
import static com.oracle.coherence.common.schema.util.AsmUtils.javaName;

import static org.objectweb.asm.Opcodes.ACC_ENUM;
import static org.objectweb.asm.Opcodes.ACC_PRIVATE;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.ACC_TRANSIENT;
import static org.objectweb.asm.Opcodes.ALOAD;
import static org.objectweb.asm.Opcodes.ANEWARRAY;
import static org.objectweb.asm.Opcodes.ARETURN;
import static org.objectweb.asm.Opcodes.ASTORE;
import static org.objectweb.asm.Opcodes.CHECKCAST;
import static org.objectweb.asm.Opcodes.DUP;
import static org.objectweb.asm.Opcodes.F_SAME;
import static org.objectweb.asm.Opcodes.GETFIELD;
import static org.objectweb.asm.Opcodes.GOTO;
import static org.objectweb.asm.Opcodes.ICONST_0;
import static org.objectweb.asm.Opcodes.IFNONNULL;
import static org.objectweb.asm.Opcodes.IF_ICMPNE;
import static org.objectweb.asm.Opcodes.ILOAD;
import static org.objectweb.asm.Opcodes.INVOKEINTERFACE;
import static org.objectweb.asm.Opcodes.INVOKESPECIAL;
import static org.objectweb.asm.Opcodes.INVOKESTATIC;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;
import static org.objectweb.asm.Opcodes.NEW;
import static org.objectweb.asm.Opcodes.PUTFIELD;
import static org.objectweb.asm.Opcodes.RETURN;

/**
 * This class instruments classes annotated with {@link PortableType} to make
 * them implement {@link PortableObject} and {@link EvolvableObject}.
 *
 * @author as  2013.07.18
 * @author Gunnar Hillert  2024.08.15
 */
@SuppressWarnings({"unchecked", "WeakerAccess", "unused"})
public class PortableTypeGenerator
    {
    // ---- constructors ----------------------------------------------------

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema  the {@link Schema} instance to use
     * @param in      the {@link InputStream} to use to read the class to instrument
     *
     * @throws IOException if there is an error
     */
    public PortableTypeGenerator(Schema schema, InputStream in)
            throws IOException
        {
        this(schema, in, false);
        }

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema  the {@link Schema} instance to use
     * @param in      the {@link InputStream} to use to read the class to instrument
     * @param fDebug  flag indicating whether to generate debug code
     *
     * @throws IOException if there is an error
     */
    public PortableTypeGenerator(Schema schema, InputStream in, boolean fDebug)
            throws IOException
        {
        this(schema, in, fDebug, new CoherenceLogger());
        }

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema  the {@link Schema} instance to use
     * @param in      the {@link InputStream} to use to read the class to instrument
     * @param fDebug  flag indicating whether to generate debug code
     * @param logger  the {@link Logger} to use
     *
     * @throws IOException if there is an error
     */
    public PortableTypeGenerator(Schema schema, InputStream in, boolean fDebug, Logger logger)
            throws IOException
        {
        this(schema, new ClassReaderInternal(in), fDebug, logger);
        }

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema   the {@link Schema} instance to use
     * @param bytes    the byte-code of the class to instrument
     * @param nOffset  the offset into the byte-code array of the start of the class
     * @param nLen     the length of the byte-code array
     * @param fDebug   flag indicating whether to generate debug code
     * @param logger   the {@link Logger} to use
     */
    public PortableTypeGenerator(Schema schema, byte[] bytes, int nOffset, int nLen, boolean fDebug, Logger logger)
        {
        this(schema, new ClassReaderInternal(bytes, nOffset, nLen), fDebug, logger);
        }

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema  the {@link Schema} instance to use
     * @param reader  the {@link ClassReader} containing the class to instrument
     * @param fDebug  flag indicating whether to generate debug code
     * @param logger  the {@link Logger} to use
     */
    public PortableTypeGenerator(Schema schema, ClassReader reader, boolean fDebug, Logger logger)
        {
        m_schema = schema;
        m_fDebug = fDebug;
        m_log    = logger;

        ClassNode cn = new ClassNode();

        reader.accept(cn, ClassReader.EXPAND_FRAMES);

        m_classNode = cn;

        com.oracle.coherence.common.schema.Type type = m_schema.findTypeByJavaName(javaName(cn.name));
        if (type != null)
            {
            m_type = (PofType) type.getExtension(PofType.class);
            }
        }

    /**
     * Create a {@link PortableTypeGenerator}.
     *
     * @param schema  the {@link Schema} instance to use
     * @param reader  the {@link ClassReaderInternal} containing the class to instrument
     * @param fDebug  flag indicating whether to generate debug code
     * @param logger  the {@link Logger} to use
     *
     * @since 25.03.1
     */
    protected PortableTypeGenerator(Schema schema, ClassReaderInternal reader, boolean fDebug, Logger logger)
        {
        m_schema = schema;
        m_fDebug = fDebug;
        m_log    = logger;

        ClassNode cn = new ClassNode();

        reader.accept(cn, ClassReader.EXPAND_FRAMES);

        m_classNode = cn;

        com.oracle.coherence.common.schema.Type<?, ?> type = m_schema.findTypeByJavaName(javaName(cn.name));
        if (type != null)
            {
            m_type = (PofType) type.getExtension(PofType.class);
            }
        }

    // ----- PortableTypeGenerator methods ----------------------------------

    /**
     * Instrument this class in isolation.
     *
     * @return true if the class was instrumented
     */
    public boolean instrumentClass()
        {
        return instrumentClass(name -> false);
        }

    /**
     * Instrument a class that is part of a batch. A portable superclass in
     * the same batch may acquire its reader constructor after this class.
     *
     * @param willInstrument  identifies classes scheduled for instrumentation by binary name
     * @return true if this class was instrumented
     * @since 26.10
     */
    public boolean instrumentClass(Predicate<String> willInstrument)
        {
        String fullName = javaName(m_classNode.name);

        if (m_type != null && m_type.getId() != 0 && !isEnum() && !isInstrumented())
            {
            m_log.info("Instrumenting type " + fullName);

            ensureTypeId();
            populatePropertyMap();
            populateFieldMap();
            implementDeserializationConstructor(willInstrument);
            validateSuperDelegates(willInstrument);
            implementEvolvableObject();

            // mark as instrumented
            addAnnotation(m_classNode, new AnnotationNode(Type.getDescriptor(Instrumented.class)));

            return true;
            }
        else
            {
            String reason = m_type == null
                            ? "Type does not exist in the schema or PofType extension is not defined"
                            : isEnum()
                                ? "Type is an enumeration"
                                : "Type is already instrumented";
            m_log.debug("Skipping type " + fullName + ". " + reason);

            return false;
            }
        }

    /**
     * Supply the Java sources used to compile this class. The generator consults
     * them when line numbers cannot distinguish field and instance initializers
     * from constructor body statements.
     *
     * @param sources  source directories or compilation units
     * @since 26.10
     */
    public void setJavaSources(List<File> sources)
        {
        m_listSources = List.copyOf(sources);
        }

    /**
     * Obtain the byte code for the current class in {@link #m_classNode}.
     *
     * @return the byte code for the current class in {@link #m_classNode}
     */
    public byte[] getClassBytes()
        {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        m_classNode.accept(writer);
        return writer.toByteArray();
        }

    /**
     * Write the byte code for the current class in {@link #m_classNode}
     * to the specified {@link OutputStream}.
     *
     * @param  out  the {@link OutputStream} to write the byte code to
     *
     * @throws IOException  if an I/O error occurs
     */
    public void writeClass(OutputStream out)
            throws IOException
        {
        out.write(getClassBytes());
        }

    /**
     * Ensure that the instrumented class implements {@link EvolvableObject}.
     */
    private void implementEvolvableObject()
        {
        boolean fDelegateToSuper = isPofType(m_classNode.superName);
        if (!m_classNode.interfaces.contains("com/tangosol/io/pof/EvolvableObject"))
            {
            m_classNode.interfaces.add("com/tangosol/io/pof/EvolvableObject");
            }

        FieldNode evolvable = new FieldNode(ACC_PRIVATE | ACC_TRANSIENT, "__evolvable$" + m_type.getId(),
                                            "Lcom/tangosol/io/Evolvable;", null, null);
        addAnnotation(evolvable, JSONB_TRANSIENT);
        m_classNode.fields.add(evolvable);

        FieldNode holder = new FieldNode(ACC_PRIVATE | ACC_TRANSIENT, "__evolvableHolder$",
                                         "Lcom/tangosol/io/pof/EvolvableHolder;", null, null);
        addAnnotation(holder, JSONB_TRANSIENT);
        m_classNode.fields.add(holder);

        implementGetEvolvable(fDelegateToSuper, evolvable);
        if (!fDelegateToSuper)
            {
            implementGetEvolvableHolder(holder);
            }

        implementWriteExternal();
        }

    /**
     * Ensure that the instrumented class has a deserialization constructor.
     */
    private void implementDeserializationConstructor(Predicate<String> willInstrument)
        {
        MethodNode ctor = findMethod("<init>", "(Lcom/tangosol/io/pof/PofReader;)V");
        if (ctor == null)
            {
            ctor = new MethodNode(ACC_PUBLIC, "<init>", "(Lcom/tangosol/io/pof/PofReader;)V", null, new String[] {"java/io/IOException"});
            ctor.visitCode();
            initializeDeserializationConstructor(ctor, willInstrument);
            
            // create nested reader for this type
            ctor.visitVarInsn(ALOAD, 1);
            ctor.visitLdcInsn(m_type.getId());
            ctor.visitMethodInsn(INVOKEINTERFACE, "com/tangosol/io/pof/PofReader",
                               "createNestedPofReader", "(I)Lcom/tangosol/io/pof/PofReader;", true);
            ctor.visitVarInsn(ASTORE, 2);

            int cPofFields = 0;

            // create versioned reader for each version and read its properties
            for (int version : m_mapProperties.keySet())
                {
                ctor.visitVarInsn(ALOAD, 2);
                ctor.visitLdcInsn(version);
                ctor.visitMethodInsn(INVOKEINTERFACE, "com/tangosol/io/pof/PofReader",
                                   "version", "(I)Lcom/tangosol/io/pof/PofReader;", true);
                ctor.visitVarInsn(ASTORE, 3);

                SortedSet<PofProperty> properties = m_mapProperties.get(version);
                for (PofProperty property : properties)
                    {
                    FieldNode field = field(property);

                    if (field == null)
                        {
                        m_log.debug("Field for property " + property.getName() + " was not found");
                        continue;
                        }

                    if ((field.access & Opcodes.ACC_STATIC) != 0 || (field.access & Opcodes.ACC_TRANSIENT) != 0)
                        {
                        // skip static or transient fields
                        continue;
                        }

                    // set the POF index only after we know we are processing this field
                    int nPofIndex = cPofFields++;

                    Type type = Type.getType(field.desc);

                    if (isDebugEnabled())
                        {
                        ctor.visitLdcInsn(
                                "reading attribute " + nPofIndex +
                                " (" + property.getName() + ") from the POF stream");
                        ctor.visitMethodInsn(INVOKESTATIC,
                                           "com/tangosol/io/pof/generator/DebugLogger", "log",
                                           "(Ljava/lang/String;)V", false);
                        }
                    ctor.visitVarInsn(ALOAD, 0);
                    ctor.visitVarInsn(ALOAD, 3);
                    ctor.visitLdcInsn(nPofIndex);

                    ReadMethod readMethod = getReadMethod(property, type);
                    readMethod.createTemplate(ctor, property, type);
                    ctor.visitVarInsn(ALOAD, 0);
                    ctor.visitFieldInsn(GETFIELD, m_classNode.name, field.name, field.desc);

                    String sDescriptor = readMethod.getDescriptor();
                    Type   resultType  = Type.getReturnType(sDescriptor);
                    String sWithDefault = sDescriptor.substring(0, sDescriptor.indexOf(')'))
                                          + resultType.getDescriptor() + ")" + resultType.getDescriptor();
                    ctor.visitMethodInsn(INVOKEINTERFACE,
                                       "com/tangosol/io/pof/PofReader",
                                       readMethod.getName(), sWithDefault, true);
                    if (type.getSort() == Type.OBJECT || "readObjectArray".equals(readMethod.getName()))
                        {
                        ctor.visitTypeInsn(CHECKCAST, type.getInternalName());
                        }
                    ctor.visitFieldInsn(PUTFIELD, m_classNode.name, field.name, field.desc);
                    }
                }

            ctor.visitVarInsn(ALOAD, 0);
            ctor.visitVarInsn(ALOAD, 2);
            ctor.visitMethodInsn(INVOKEVIRTUAL, m_classNode.name,
                               "readEvolvable", "(Lcom/tangosol/io/pof/PofReader;)V", false);

            ctor.visitInsn(RETURN);
            ctor.visitMaxs(0, 0);
            ctor.visitEnd();

            m_classNode.methods.add(ctor);
            m_log.debug("Implemented deserialization constructor");
            }
        else if ((ctor.access & ACC_PUBLIC) == 0)
            {
            m_log.debug("Class " + m_classNode.name + " has a non-public deserialization constructor. Making it public.");
            ctor.access = ACC_PUBLIC;
            }
        }

    /**
     * Select a valid constructor delegation and establish this class's defaults.
     */
    private void initializeDeserializationConstructor(MethodNode ctor, Predicate<String> willInstrument)
        {
        String sReaderCtor = "(Lcom/tangosol/io/pof/PofReader;)V";
        boolean fPortableSuper = isPofType(m_classNode.superName);
        MethodNode defaultCtor = findMethod("<init>", "()V");

        ctor.visitVarInsn(ALOAD, 0);
        if (!fPortableSuper && defaultCtor != null)
            {
            // the original constructor executes initializers and any this() chain exactly once
            ctor.visitMethodInsn(INVOKESPECIAL, m_classNode.name, "<init>", "()V", false);
            return;
            }

        ClassNode superClass = readClassMetadata(m_classNode.superName);
        MethodNode readerCtor = null;
        MethodNode superDefaultCtor = null;
        for (MethodNode method : superClass.methods)
            {
            if ("<init>".equals(method.name) && isAccessibleSuperConstructor(method, superClass))
                {
                if (sReaderCtor.equals(method.desc))
                    {
                    readerCtor = method;
                    }
                else if ("()V".equals(method.desc))
                    {
                    superDefaultCtor = method;
                    }
                }
            }

        // a portable superclass's reader constructor may be generated later in this instrumentation pass
        boolean fGeneratedReader = fPortableSuper && !hasAnnotation(superClass, Instrumented.class)
                                   && willInstrument.test(javaName(superClass.name));
        if (readerCtor != null || fGeneratedReader)
            {
            ctor.visitVarInsn(ALOAD, 1);
            ctor.visitMethodInsn(INVOKESPECIAL, m_classNode.superName, "<init>", sReaderCtor, false);
            }
        else if (!fPortableSuper && superDefaultCtor != null)
            {
            ctor.visitMethodInsn(INVOKESPECIAL, m_classNode.superName, "<init>", "()V", false);
            }
        else
            {
            throw constructorError(fPortableSuper
                    ? "portable superclass " + javaName(superClass.name) + " has no accessible PofReader constructor"
                    : "no accessible superclass PofReader or no-argument constructor");
            }

        copyInstanceInitializers(ctor, readerCtor != null || fGeneratedReader);
        }

    /**
     * Read superclass metadata without loading or initializing application classes.
     */
    private ClassNode readClassMetadata(String sName)
        {
        ClassNode cached = m_mapMetadata.get(sName);
        if (cached != null)
            {
            return cached;
            }
        String sResource = sName + ".class";
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        try
            {
            URL[] urls = new URL[m_listClassPath.size()];
            for (int i = 0; i < urls.length; ++i)
                {
                urls[i] = m_listClassPath.get(i).toURI().toURL();
                }
            // inspect application bytecode without loading classes or retaining jar handles
            try (URLClassLoader applicationLoader = new URLClassLoader(urls, null))
                {
                InputStream stream = applicationLoader.getResourceAsStream(sResource);
                if (stream == null)
                    {
                    stream = contextLoader == null ? ClassLoader.getSystemResourceAsStream(sResource)
                                                   : contextLoader.getResourceAsStream(sResource);
                    }
                if (stream == null)
                    {
                    throw constructorError("cannot resolve class " + javaName(sName));
                    }
                try (InputStream in = stream)
                    {
                    ClassNode node = new ClassNode();
                    new ClassReaderInternal(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.EXPAND_FRAMES);
                    m_mapMetadata.put(sName, node);
                    return node;
                    }
                }
            }
        catch (IOException e)
            {
            throw new IllegalArgumentException("Cannot inspect superclass of " + javaName(m_classNode.name), e);
            }
        }

    /**
     * Check the methods that generated bytecode will inherit or invoke on an
     * external portable parent, even when the child supplies its own reader.
     */
    private void validateSuperDelegates(Predicate<String> willInstrument)
        {
        boolean delegates = isPofType(m_classNode.superName);
        for (Method method : List.of(new Method("getEvolvableHolder", "()Lcom/tangosol/io/pof/EvolvableHolder;"),
                                     new Method("getEvolvable", "(I)Lcom/tangosol/io/Evolvable;"),
                                     new Method("writeExternal", "(Lcom/tangosol/io/pof/PofWriter;)V")))
            {
            String name = method.getName();
            String desc = method.getDescriptor();
            MethodNode own = findMethod(name, desc);
            boolean overrides = !delegates || !"getEvolvableHolder".equals(name) || own != null;
            boolean generated = false;
            Set<String> interfaces = new HashSet<>();
            MethodNode inherited = null;
            boolean classDeclaration = false;
            for (String parent = m_classNode.superName; parent != null; )
                {
                ClassNode node = readClassMetadata(parent);
                MethodNode declared = findMethod(node, name, desc);
                boolean portable = isPofType(parent) || hasAnnotation(node, PortableType.class);
                boolean scheduled = portable && !hasAnnotation(node, Instrumented.class)
                        && willInstrument.test(javaName(parent));
                classDeclaration |= declared != null;
                if (declared != null && isInheritedMethod(node, declared, m_classNode))
                    {
                    if (inherited == null)
                        {
                        inherited = declared;
                        }
                    if (overrides && (declared.access & Opcodes.ACC_FINAL) != 0)
                        {
                        throw new IllegalArgumentException("Cannot override final " + javaName(parent) + "." + name
                                + desc + " on " + javaName(m_classNode.name));
                        }
                    }
                if (delegates && portable && !scheduled && !"getEvolvableHolder".equals(name)
                        && node.fields.stream().anyMatch(f -> (f.access & (Opcodes.ACC_STATIC | ACC_TRANSIENT
                                                                          | Opcodes.ACC_SYNTHETIC)) == 0)
                        && (declared == null ? !suppliesInterfaceDefault(node, name, desc) : !isConcretePublicMethod(declared)))
                    {
                    throw new IllegalArgumentException("Portable superclass " + javaName(parent)
                            + " declares persistent fields but has no concrete public " + name + desc
                            + " for its type; instrument it before packaging");
                    }
                generated |= scheduled;
                interfaces.addAll(node.interfaces);
                parent = node.superName;
                }
            if (delegates && !generated && (own == null || !isConcretePublicMethod(own)))
                {
                var defaultMethod = inherited == null ? interfaceDefault(interfaces, name, desc) : null;
                if (defaultMethod == null && (inherited == null || !isConcretePublicMethod(inherited)))
                    {
                    throw new IllegalArgumentException("Portable superclass " + javaName(m_classNode.superName)
                            + " of " + javaName(m_classNode.name) + " has no concrete public " + name + desc
                            + "; instrument the superclass before packaging it");
                    }
                if (classDeclaration && defaultMethod != null && !"getEvolvableHolder".equals(name))
                    {
                    // A class Methodref also resolves private declarations. Use I.super.m for this default.
                    interfaces.add(defaultMethod.getKey());
                    String iface = interfaces.stream().sorted().filter(i -> accessibleType(i)
                            && (readClassMetadata(i).permittedSubclasses == null
                                || readClassMetadata(i).permittedSubclasses.contains(m_classNode.name))
                            && defaultMethod.equals(interfaceDefault(Set.of(i), name, desc))).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("Cannot generate " + name + desc + " on " + javaName(m_classNode.name)
                                    + ": no accessible permitted superinterface for " + name + "; implement the method explicitly"));
                    if (!m_classNode.interfaces.contains(iface))
                        {
                        m_classNode.interfaces.add(iface);
                        }
                    m_mapDefaultDelegates.put(name, iface);
                    }
                }
            }
        }

    private void invokeSuperDelegate(MethodNode method, String name, String descriptor)
        {
        String iface = m_mapDefaultDelegates.get(name);
        method.visitMethodInsn(INVOKESPECIAL, iface == null ? m_classNode.superName : iface, name, descriptor, iface != null);
        }

    /**
     * A portable level may introduce its own serialization implementation via
     * a direct interface. A class method inherited from a grandparent takes
     * precedence over that default and cannot establish support for this level.
     */
    private boolean suppliesInterfaceDefault(ClassNode node, String name, String desc)
        {
        var introduced = interfaceDefault(new HashSet<>(node.interfaces), name, desc);
        if (introduced == null)
            {
            return false;
            }
        Set<String> inheritedInterfaces = new HashSet<>();
        for (String parent = node.superName; parent != null; )
            {
            ClassNode ancestor = readClassMetadata(parent);
            MethodNode method = findMethod(ancestor, name, desc);
            if (method != null && isInheritedMethod(ancestor, method, node))
                {
                return false;
                }
            inheritedInterfaces.addAll(ancestor.interfaces);
            parent = ancestor.superName;
            }
        var inherited = interfaceDefault(inheritedInterfaces, name, desc);
        inheritedInterfaces.addAll(node.interfaces);
        return !introduced.equals(inherited) && introduced.equals(interfaceDefault(inheritedInterfaces, name, desc));
        }

    private boolean accessibleType(String name)
        {
        if (name.startsWith("["))
            {
            Type element = Type.getType(name).getElementType();
            return element.getSort() != Type.OBJECT || accessibleType(element.getInternalName());
            }
        return packageName(name).equals(packageName(m_classNode.name)) || (readClassMetadata(name).access & ACC_PUBLIC) != 0;
        }

    private static boolean isInheritedMethod(ClassNode owner, MethodNode method, ClassNode child)
        {
        return (method.access & (ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0
                && ((method.access & (ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
                    || packageName(owner.name).equals(packageName(child.name)));
        }

    private Map.Entry<String, MethodNode> interfaceDefault(Set<String> interfaces, String name, String desc)
        {
        // only maximally specific declarations take part in interface method resolution
        Map<String, MethodNode> declarations = new HashMap<>();
        Set<String> ancestors = new HashSet<>();
        for (String iface : interfaces)
            {
            collectInterfaceMethods(iface, name, desc, declarations, ancestors, false);
            }
        declarations.keySet().removeAll(ancestors);
        var defaults = declarations.entrySet().stream().filter(e -> isConcretePublicMethod(e.getValue())).toList();
        return defaults.size() == 1 ? defaults.get(0) : null;
        }

    private void collectInterfaceMethods(String iface, String name, String desc,
                                         Map<String, MethodNode> declarations, Set<String> ancestors, boolean shadowed)
        {
        ClassNode node = readClassMetadata(iface);
        for (MethodNode method : node.methods)
            {
            if (name.equals(method.name) && desc.equals(method.desc)
                    && (method.access & (ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0)
                {
                declarations.put(iface, method);
                if (shadowed)
                    {
                    ancestors.add(iface);
                    }
                shadowed = true;
                break;
                }
            }
        for (String parent : node.interfaces)
            {
            collectInterfaceMethods(parent, name, desc, declarations, ancestors, shadowed);
            }
        }

    private static boolean isConcretePublicMethod(MethodNode method)
        {
        return (method.access & (ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) == ACC_PUBLIC;
        }

    /**
     * Determine whether a direct superclass constructor is accessible.
     */
    private boolean isAccessibleSuperConstructor(MethodNode method, ClassNode superClass)
        {
        if ((method.access & Opcodes.ACC_PRIVATE) != 0)
            {
            String sHost = m_classNode.nestHostClass == null ? m_classNode.name : m_classNode.nestHostClass;
            String sSuperHost = superClass.nestHostClass == null ? superClass.name : superClass.nestHostClass;
            return sHost.equals(sSuperHost);
            }
        return (method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
               || packageName(m_classNode.name).equals(packageName(m_classNode.superName));
        }

    private static String packageName(String sName)
        {
        int of = sName.lastIndexOf('/');
        return of < 0 ? "" : sName.substring(0, of);
        }

    /**
     * Copy declaration/instance initializer instructions, in source order, from
     * a constructor that directly invokes super. Line information distinguishes
     * these instructions from the constructor body. Constructor parameters and
     * unbounded fragments are rejected instead of guessing at their meaning.
     */
    private void copyInstanceInitializers(MethodNode target, boolean restoredSuper)
        {
        // records cannot declare instance initializers or additional instance fields
        if ((m_classNode.access & Opcodes.ACC_RECORD) != 0)
            {
            return;
            }
        for (MethodNode source : m_classNode.methods)
            {
            if (!"<init>".equals(source.name))
                {
                continue;
                }
            MethodInsnNode call = findConstructorInvocation(source);
            int nLine = -1;
            int nStartLine = -1;
            int nEndLine = -1;
            AbstractInsnNode returnInsn = null;
            int cReturns = 0;
            for (AbstractInsnNode insn : source.instructions)
                {
                if (insn instanceof LineNumberNode line)
                    {
                    nLine = line.line;
                    }
                if (insn == call)
                    {
                    nStartLine = nLine;
                    }
                if (insn.getOpcode() == RETURN)
                    {
                    nEndLine = Math.max(nEndLine, nLine);
                    returnInsn = insn;
                    ++cReturns;
                    }
                }
            if (call == null || !call.owner.equals(m_classNode.superName))
                {
                continue;
                }

            AbstractInsnNode first = call.getNext();
            AbstractInsnNode end = first;
            while (end != null && end.getOpcode() < 0 && !(end instanceof LineNumberNode))
                {
                end = end.getNext();
                }
            if (end == null)
                {
                return;
                }
            if (end.getOpcode() == RETURN)
                {
                return;
                }
            // A source-confirmed implicit constructor has no body after its
            // initializers. javac can attribute RETURN to any preceding field.
            if ("()V".equals(source.desc) && "()V".equals(call.desc) && cReturns == 1
                    && m_classNode.methods.stream().filter(method -> "<init>".equals(method.name)).count() == 1)
                {
                InitializerSource layout = initializerSource();
                if (layout != null && layout.implicit())
                    {
                    copyInitializerRange(source, target, first, returnInsn, restoredSuper);
                    return;
                    }
                if (layout == null && end instanceof LineNumberNode line && line.line > nStartLine)
                    {
                    throw constructorError("ambiguous no-argument constructor; supply its Java source on a JDK");
                    }
                }
            if (nStartLine < 0 || nEndLine < 0)
                {
                throw constructorError("initializer source boundaries are unavailable (compile with line information)");
                }
            if (!(end instanceof LineNumberNode))
                {
                throw constructorError("initializer and constructor body have no distinct source boundaries");
                }

            if (nEndLine < nStartLine)
                {
                throw constructorError("cannot separate instance initializers from the constructor body");
                }
            nLine = nStartLine;
            for (; end != null; end = end.getNext())
                {
                if (end instanceof LineNumberNode line)
                    {
                    nLine = line.line;
                    if (nLine >= nStartLine && nLine <= nEndLine)
                        {
                        if (nLine == nStartLine || nLine == nEndLine)
                            {
                            AbstractInsnNode next = line.getNext();
                            while (next != null && next.getOpcode() < 0)
                                {
                                next = next.getNext();
                                }
                            if (next != null && next.getOpcode() != RETURN)
                                {
                                InitializerSource layout = initializerSource();
                                if (layout == null || layout.initializers().contains((long) nLine)
                                        && layout.statements().contains((long) nLine))
                                    {
                                    throw constructorError("initializer and constructor share source boundaries");
                                    }
                                if (layout.initializers().contains((long) nLine))
                                    {
                                    continue;
                                    }
                                }
                            }
                        end = line.start;
                        break;
                        }
                    }
                }
            if (end == null)
                {
                throw constructorError("cannot separate instance initializers from the constructor body");
                }
            copyInitializerRange(source, target, first, end, restoredSuper);
            return;
            }
        throw constructorError("no constructor with a resolvable direct superclass invocation");
        }

    private InitializerSource initializerSource()
        {
        if (m_fSourceChecked)
            {
            return m_initializerSource;
            }
        m_fSourceChecked = true;
        String pkg = packageName(m_classNode.name);
        String sourceName = m_classNode.sourceFile;
        if (sourceName != null && sourceName.endsWith(".java") && new File(sourceName).getName().equals(sourceName)
                && ModuleLayer.boot().findModule("jdk.compiler").isPresent())
            {
            String relative = pkg.isEmpty() ? sourceName : pkg + "/" + sourceName;
            String localName = m_classNode.name.substring(m_classNode.name.lastIndexOf('/') + 1);
            for (File source : m_listSources)
                {
                File file = source.isDirectory() ? new File(source, relative) : source;
                if (file.getName().equals(sourceName) && file.isFile())
                    {
                    m_initializerSource = JavaSource.read(file, javaName(pkg), localName);
                    if (m_initializerSource != null)
                        {
                        return m_initializerSource;
                        }
                    }
                }
            }
        return null;
        }

    private record InitializerSource(boolean implicit, Set<Long> initializers, Set<Long> statements) {}

    /**
     * Use the JDK parser only for ambiguous Java class files. Parsing runs no
     * annotation processors and does not require dependencies to be resolved.
     */
    private static class JavaSource
        {
        static InitializerSource read(File file, String pkg, String localName)
            {
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null)
                {
                return null;
                }
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null, null))
                {
                JavacTask task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"),
                        null, manager.getJavaFileObjects(file));
                for (CompilationUnitTree unit : task.parse())
                    {
                    if (!pkg.equals(unit.getPackageName() == null ? "" : unit.getPackageName().toString())
                            || diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR))
                        {
                        return null;
                        }
                    ClassTree type = findType(unit.getTypeDecls(), localName);
                    if (type == null)
                        {
                        return null;
                        }
                    boolean implicit = true;
                    Set<Long> initializers = new HashSet<>();
                    Set<Long> statements   = new HashSet<>();
                    SourcePositions positions = Trees.instance(task).getSourcePositions();
                    for (Tree member : type.getMembers())
                        {
                        if (member instanceof MethodTree method && method.getReturnType() == null)
                            {
                            implicit = false;
                            for (Tree statement : method.getBody().getStatements())
                                {
                                addLines(statements, statement, unit, positions);
                                }
                            }
                        else if (member instanceof VariableTree var && var.getInitializer() != null
                                && !var.getModifiers().getFlags().contains(javax.lang.model.element.Modifier.STATIC))
                            {
                            addLines(initializers, var, unit, positions);
                            }
                        else if (member instanceof BlockTree block && !block.isStatic())
                            {
                            addLines(initializers, block, unit, positions);
                            }
                        }
                    return new InitializerSource(implicit, initializers, statements);
                    }
                return null;
                }
            catch (IOException e)
                {
                throw new IllegalArgumentException("Cannot parse " + file, e);
                }
            }

        private static void addLines(Set<Long> lines, Tree tree, CompilationUnitTree unit, SourcePositions positions)
            {
            long start = positions.getStartPosition(unit, tree);
            long end   = positions.getEndPosition(unit, tree);
            if (start >= 0 && end > start)
                {
                long last = unit.getLineMap().getLineNumber(end - 1);
                for (long line = unit.getLineMap().getLineNumber(start); line <= last; ++line)
                    {
                    lines.add(line);
                    }
                }
            }

        private static ClassTree findType(List<? extends Tree> members, String name)
            {
            for (Tree member : members)
                {
                if (member instanceof ClassTree type)
                    {
                    String simple = type.getSimpleName().toString();
                    if (name.equals(simple))
                        {
                        return type;
                        }
                    if (name.startsWith(simple + "$"))
                        {
                        ClassTree result = findType(type.getMembers(), name.substring(simple.length() + 1));
                        if (result != null)
                            {
                            return result;
                            }
                        }
                    }
                }
            return null;
            }
        }

    /**
     * Locate the invocation on uninitialized this, excluding objects constructed
     * while evaluating superclass arguments.
     */
    private MethodInsnNode findConstructorInvocation(MethodNode source)
        {
        List<MethodInsnNode> calls = new ArrayList<>();
        for (AbstractInsnNode insn : source.instructions)
            {
            if (insn instanceof MethodInsnNode method)
                {
                calls.add(method);
                }
            }
        MethodInsnNode[] result = new MethodInsnNode[1];
        source.accept(new AnalyzerAdapter(Opcodes.ASM9, m_classNode.name, source.access,
                                          source.name, source.desc, null)
            {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf)
                {
                MethodInsnNode call = calls.get(m_iCall++);
                if (result[0] == null && opcode == INVOKESPECIAL && "<init>".equals(name) && stack != null)
                    {
                    int cArgs = 0;
                    for (Type argument : Type.getArgumentTypes(descriptor))
                        {
                        cArgs += argument.getSize();
                        }
                    int ofReceiver = stack.size() - cArgs - 1;
                    if (ofReceiver >= 0 && Opcodes.UNINITIALIZED_THIS.equals(stack.get(ofReceiver)))
                        {
                        result[0] = call;
                        }
                    }
                super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                }

            private int m_iCall;
            });
        return result[0];
        }

    /**
     * Copy a closed initializer fragment, adapting frame locals to (this, reader).
     */
    private void copyInitializerRange(MethodNode source, MethodNode target,
                                      AbstractInsnNode first, AbstractInsnNode end, boolean restoredSuper)
        {
        if (first == end)
            {
            return;
            }
        List<AbstractInsnNode> instructions = new ArrayList<>();
        Map<LabelNode, LabelNode> labels = new HashMap<>();
        Type[] arguments = Type.getArgumentTypes(source.desc);
        int cParameterSlots = 1;
        for (Type argument : arguments)
            {
            cParameterSlots += argument.getSize();
            }
        for (AbstractInsnNode insn = first; insn != end; insn = insn.getNext())
            {
            if (insn == null)
                {
                throw constructorError("invalid initializer boundaries");
                }
            int iLocal = insn instanceof VarInsnNode var ? var.var
                         : insn instanceof IincInsnNode increment ? increment.var : -1;
            if (iLocal > 0 && iLocal < cParameterSlots
                    || iLocal == 0 && insn.getOpcode() != ALOAD)
                {
                throw constructorError("instance initializer uses constructor parameters");
                }
            instructions.add(insn);
            if (insn instanceof LabelNode label)
                {
                labels.put(label, new LabelNode());
                }
            }
        InitializerReplay replay = new InitializerReplay();
        if (restoredSuper)
            {
            try
                {
                // Instantiating this class already initialized its superclass chain and default-bearing interfaces.
                replay.classInitialization(m_classNode.name, false);
                replay.inspect(m_classNode.name, source, instructions, new InitializerAnalyzer.Invocation(InitializerAnalyzer.SELF, List.of()));
                }
            catch (IllegalArgumentException e)
                {
                throw constructorError(e.getMessage());
                }
            }
        if (end instanceof LabelNode label)
            {
            labels.put(label, new LabelNode());
            }
        for (AbstractInsnNode insn : instructions)
            {
            if (insn instanceof JumpInsnNode jump && !labels.containsKey(jump.label)
                    || insn instanceof LookupSwitchInsnNode lookup
                       && (!labels.containsKey(lookup.dflt) || !labels.keySet().containsAll(lookup.labels))
                    || insn instanceof TableSwitchInsnNode table
                       && (!labels.containsKey(table.dflt) || !labels.keySet().containsAll(table.labels)))
                {
                throw constructorError("instance initializer has control flow outside its source boundaries");
                }
            }
        int ofFirst = source.instructions.indexOf(first);
        int ofEnd   = source.instructions.indexOf(end);
        for (TryCatchBlockNode handler : source.tryCatchBlocks)
            {
            if (source.instructions.indexOf(handler.start) >= ofEnd
                    || source.instructions.indexOf(handler.end) <= ofFirst)
                {
                continue;
                }
            if (!labels.containsKey(handler.start) || !labels.containsKey(handler.end)
                    || !labels.containsKey(handler.handler) || handler.handler == end)
                {
                throw constructorError("instance initializer has an overlapping exception handler");
                }
            target.tryCatchBlocks.add(new TryCatchBlockNode(labels.get(handler.start), labels.get(handler.end),
                                                           labels.get(handler.handler), handler.type));
            }
        for (AbstractInsnNode insn : instructions)
            {
            AbstractInsnNode copy = insn.clone(labels);
            if (copy instanceof FrameNode frame)
                {
                List<Object> locals = new ArrayList<>(Arrays.asList(m_classNode.name,
                                                                   "com/tangosol/io/pof/PofReader"));
                if (frame.local.size() > arguments.length + 1)
                    {
                    locals.addAll(frame.local.subList(arguments.length + 1, frame.local.size()));
                    }
                frame.local = locals;
                }
            else if (copy instanceof VarInsnNode var && var.var >= cParameterSlots)
                {
                var.var = var.var - cParameterSlots + 2;
                }
            else if (copy instanceof IincInsnNode increment)
                {
                increment.var = increment.var - cParameterSlots + 2;
                }
            if (insn instanceof MethodInsnNode call)
                {
                replay.prepareCall(call, (MethodInsnNode) copy, target.instructions);
                }
            target.instructions.add(copy);
            }
        if (end instanceof LabelNode label)
            {
            target.instructions.add(labels.get(label));
            target.instructions.add(new FrameNode(Opcodes.F_NEW, 2,
                    new Object[] {m_classNode.name, "com/tangosol/io/pof/PofReader"}, 0, new Object[0]));
            }
        }

    private static final Handle FOREIGN_MEMBER = new Handle(Opcodes.H_INVOKESTATIC, "com/tangosol/io/pof/PofHelper",
            "linkInitializerMember", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/invoke/CallSite;", false);

    private record InitializerCall(String owner, MethodNode method, boolean guarded) {}

    /**
     * Inspect helper implementations once, but emit a check at each call site.
     * Private replay copies let calls inside local helpers retain their branches
     * without changing the helper used by ordinary application code.
     */
    private class InitializerReplay
        {
        void inspect(String owner, MethodNode body, Iterable<AbstractInsnNode> instructions, InitializerAnalyzer.Invocation invocation)
            {
            if (!checked.computeIfAbsent(body, k -> new HashSet<>()).add(invocation))
                {
                return;
                }
            InitializerAnalyzer analyzer = new InitializerAnalyzer(m_classNode, body, invocation);
            Frame<BasicValue>[] frames;
            try
                {
                frames = analyzer.analyze(owner, body);
                }
            catch (AnalyzerException e)
                {
                throw new IllegalArgumentException("cannot analyze initializer in " + javaName(owner) + "." + body.name, e);
                }
            for (AbstractInsnNode insn : instructions)
                {
                Frame<BasicValue> frame = frames[body.instructions.indexOf(insn)];
                if (frame == null)
                    {
                    continue;
                    }
                if (insn.getOpcode() == NEW)
                    {
                    classInitialization(((TypeInsnNode) insn).desc, true);
                    }
                else if (insn instanceof FieldInsnNode field && (field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC)
                        && !isPlatformType(field.owner))
                    {
                    String declaring = fieldOwner(field.owner, field, new HashSet<>());
                    if (declaring == null)
                        {
                        throw new IllegalArgumentException("cannot resolve initializer field " + field.name);
                        }
                    classInitialization(declaring, true);
                    }
                analyzer.check(insn, frame, this::inspectCall, call -> isReadOnly(call, new HashSet<>()));
                }
            }

        private String fieldOwner(String owner, FieldInsnNode field, Set<String> seen)
            {
            if (owner == null || !seen.add(owner))
                {
                return null;
                }
            ClassNode node = owner.equals(m_classNode.name) ? m_classNode : readClassMetadata(owner);
            if (node.fields.stream().anyMatch(f -> field.name.equals(f.name) && field.desc.equals(f.desc)))
                {
                return owner;
                }
            for (String iface : node.interfaces)
                {
                String declaring = fieldOwner(iface, field, seen);
                if (declaring != null)
                    {
                    return declaring;
                    }
                }
            return fieldOwner(node.superName, field, seen);
            }

        private boolean isPlatformType(String owner)
            {
            return ClassLoader.getPlatformClassLoader().getResource(owner + ".class") != null;
            }

        // The first active use on a receiving member can run application code even before a helper constructor or method.
        private void classInitialization(String owner, boolean inspect)
            {
            if (owner == null || !initialized.add(owner) || isPlatformType(owner))
                {
                return;
                }
            ClassNode node = owner.equals(m_classNode.name) ? m_classNode : readClassMetadata(owner);
            if ((node.access & Opcodes.ACC_INTERFACE) == 0)
                {
                classInitialization(node.superName, inspect);
                node.interfaces.forEach(iface -> defaultInterfaceInitialization(iface, inspect));
                }
            MethodNode initializer = findMethod(node, "<clinit>", "()V");
            if (inspect && initializer != null)
                {
                inspect(owner, initializer, initializer.instructions, new InitializerAnalyzer.Invocation(null, List.of()));
                }
            }

        private void defaultInterfaceInitialization(String owner, boolean inspect)
            {
            if (!defaultInterfaces.add(owner) || isPlatformType(owner))
                {
                return;
                }
            ClassNode node = readClassMetadata(owner);
            node.interfaces.forEach(iface -> defaultInterfaceInitialization(iface, inspect));
            if (node.methods.stream().anyMatch(method -> (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | ACC_PRIVATE)) == 0))
                {
                classInitialization(owner, inspect);
                }
            }

        private void inspectCall(MethodInsnNode call, InitializerAnalyzer.Invocation invocation)
            {
            BasicValue receiver = invocation.receiver();
            boolean self = receiver == InitializerAnalyzer.SELF;
            String actual = call.owner;
            boolean allocated = receiver instanceof InitializerAnalyzer.Allocation;
            if (receiver instanceof InitializerAnalyzer.Allocation allocation)
                {
                if (allocation.types.size() > 1)
                    {
                    for (Type type : allocation.types)
                        {
                        inspectCall(call, new InitializerAnalyzer.Invocation(new InitializerAnalyzer.Allocation(type), invocation.arguments()));
                        }
                    return;
                    }
                actual = allocation.types.iterator().next().getInternalName();
                }
            if (InitializerAnalyzer.isArrayClone(call))
                {
                return;
                }
            if (!self && verifiedPlatformCall(call, invocation, actual))
                {
                return;
                }
            InitializerCall target = resolve(call, self ? m_classNode : readClassMetadata(actual));
            if (call.getOpcode() == INVOKESTATIC)
                {
                classInitialization(target.owner(), true);
                }
            if (self)
                {
                calls.put(call, target);
                }
            else if (target.guarded() && !allocated)
                {
                throw new IllegalArgumentException("cannot verify initializer call to " + call.name);
                }
            inspect(target.owner(), target.method(), target.method().instructions, invocation);
            }

        // Restrict opaque platform calls to known contracts. Other Java methods undergo the same
        // inspection as application code, since even a JDK method with no arguments can call back into the application.
        private boolean verifiedPlatformCall(MethodInsnNode call, InitializerAnalyzer.Invocation invocation, String actual)
            {
            if (call.owner.equals("java/lang/Object") && call.name.equals("<init>"))
                {
                return true;
                }
            if (!actual.equals(call.owner))
                {
                return false;
                }
            boolean intrinsic = switch (call.owner)
                {
                case "java/lang/Math", "java/lang/StrictMath" -> call.getOpcode() == INVOKESTATIC;
                case "java/lang/System" -> call.name.equals("nanoTime") || call.name.equals("currentTimeMillis")
                        || call.name.equals("identityHashCode");
                case "java/lang/Boolean", "java/lang/Byte", "java/lang/Short", "java/lang/Character",
                     "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double" -> call.name.equals("valueOf");
                case "java/util/List", "java/util/Set", "java/util/Map" -> call.getOpcode() == INVOKESTATIC && call.name.equals("of");
                case "java/util/ArrayList", "java/util/LinkedList", "java/util/ArrayDeque", "java/util/HashMap",
                     "java/util/LinkedHashMap", "java/util/HashSet", "java/util/LinkedHashSet",
                     "java/util/TreeSet", "java/util/TreeMap" -> call.name.equals("<init>");
                default -> false;
                };
            if (intrinsic && !call.owner.equals("java/util/List")
                    && invocation.arguments().stream().anyMatch(value -> !InitializerAnalyzer.callbackFree(value)))
                {
                throw new IllegalArgumentException("cannot verify initializer callbacks in " + javaName(call.owner) + "." + call.name);
                }
            return intrinsic;
            }

        InitializerCall resolve(MethodInsnNode call, ClassNode runtime)
            {
            ClassNode symbolic = m_classNode.name.equals(call.owner) ? m_classNode : readClassMetadata(call.owner);
            var resolved = initializerMethod(symbolic, call, false);
            if (resolved == null)
                {
                throw new IllegalArgumentException("cannot resolve initializer call to " + call.name);
                }
            boolean virtual = call.getOpcode() != INVOKESTATIC && call.getOpcode() != INVOKESPECIAL
                    && (resolved.getValue().access & (ACC_PRIVATE | Opcodes.ACC_FINAL)) == 0;
            var implementation = resolved;
            if (virtual)
                {
                ClassNode declaring = m_classNode.name.equals(resolved.getKey()) ? m_classNode : readClassMetadata(resolved.getKey());
                if ((declaring.access & Opcodes.ACC_INTERFACE) != 0)
                    {
                    implementation = initializerMethod(runtime, call, true);
                    }
                else
                    {
                    // A same-package override can widen access for subclasses in other packages.
                    List<ClassNode> hierarchy = new ArrayList<>();
                    for (ClassNode node = runtime; !node.name.equals(declaring.name); node = readClassMetadata(node.superName))
                        {
                        hierarchy.add(node);
                        }
                    Collections.reverse(hierarchy);
                    for (ClassNode node : hierarchy)
                        {
                        MethodNode method = findMethod(node, call.name, call.desc);
                        if (method != null && (method.access & (ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0
                                && ((implementation.getValue().access & (ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
                                    || packageName(node.name).equals(packageName(implementation.getKey()))))
                            {
                            implementation = Map.entry(node.name, method);
                            }
                        }
                    }
                }
            if (implementation == null || (implementation.getValue().access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0)
                {
                throw new IllegalArgumentException("cannot verify initializer call to " + call.name);
                }
            MethodNode helper = implementation.getValue();
            boolean guarded = virtual && (runtime.access & Opcodes.ACC_FINAL) == 0
                    && (helper.access & (ACC_PRIVATE | Opcodes.ACC_FINAL)) == 0;
            return new InitializerCall(implementation.getKey(), helper, guarded);
            }

        boolean prepareCall(MethodInsnNode original, MethodInsnNode copy, InsnList before)
            {
            InitializerCall target = calls.get(original);
            if (target == null)
                {
                return false;
                }
            guard(target, before, null);
            Set<InitializerCall> nested = new java.util.LinkedHashSet<>();
            collectGuards(target.method(), nested, new HashSet<>());
            if (nested.isEmpty())
                {
                return false;
                }
            if (!target.owner().equals(m_classNode.name) && !canRelocate(target))
                {
                // Keep caller-dependent bytecode in its declaring class. Verify its possible dispatches before entry.
                nested.forEach(call -> guard(call, before, null));
                return false;
                }
            callReplayCopy(copy, target);
            return true;
            }

        private void callReplayCopy(MethodInsnNode call, InitializerCall target)
            {
            MethodNode replay = replayCopy(target);
            call.setOpcode(INVOKESPECIAL);
            call.owner = m_classNode.name;
            call.name = replay.name;
            call.itf = false;
            }

        private void collectGuards(MethodNode method, Set<InitializerCall> guards, Set<MethodNode> seen)
            {
            if (seen.add(method))
                {
                for (AbstractInsnNode insn : method.instructions)
                    {
                    InitializerCall nested = calls.get(insn);
                    if (nested != null)
                        {
                        if (nested.guarded())
                            {
                            guards.add(nested);
                            }
                        collectGuards(nested.method(), guards, seen);
                        }
                    }
                }
            }

        private boolean accessibleDescriptor(String descriptor)
            {
            Type type = Type.getType(descriptor);
            if (type.getSort() == Type.METHOD)
                {
                return accessibleDescriptor(type.getReturnType().getDescriptor()) && Arrays.stream(type.getArgumentTypes())
                        .allMatch(arg -> accessibleDescriptor(arg.getDescriptor()));
                }
            return type.getSort() != Type.OBJECT && type.getSort() != Type.ARRAY || accessibleType(type.getInternalName());
            }

        private boolean canRelocate(InitializerCall target)
            {
            MethodNode method = target.method();
            if (!accessibleDescriptor(method.desc) || method.tryCatchBlocks.stream()
                    .anyMatch(handler -> handler.type != null && !accessibleType(handler.type)))
                {
                return false;
                }
            for (AbstractInsnNode insn : method.instructions)
                {
                if (insn instanceof MethodInsnNode call && (!accessibleDescriptor(call.desc) || !accessibleType(call.owner))
                        || insn instanceof FieldInsnNode field && (!accessibleDescriptor(field.desc) || !accessibleType(field.owner))
                        || insn instanceof TypeInsnNode type && !accessibleType(type.desc)
                        || insn instanceof MultiANewArrayInsnNode array && !accessibleType(array.desc)
                        || insn instanceof InvokeDynamicInsnNode indy && !indy.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")
                        || insn instanceof LdcInsnNode ldc && !(ldc.cst instanceof Number || ldc.cst instanceof String
                                || ldc.cst instanceof Type type && type.getSort() != Type.METHOD && accessibleDescriptor(type.getDescriptor())))
                    {
                    return false;
                    }
                if (insn instanceof MethodInsnNode call && !InitializerAnalyzer.isArrayClone(call))
                    {
                    var member = initializerMethod(readClassMetadata(call.owner), call, false);
                    if (member != null && (call.name.equals("<init>") && (member.getValue().access & ACC_PUBLIC) == 0
                            || hasCallerSensitiveAnnotation(member.getValue())))
                        {
                        return false;
                        }
                    }
                }
            return true;
            }

        private boolean hasCallerSensitiveAnnotation(MethodNode method)
            {
            return method.visibleAnnotations != null && method.visibleAnnotations.stream()
                    .anyMatch(annotation -> annotation.desc.equals("Ljdk/internal/reflect/CallerSensitive;")
                            || annotation.desc.equals("Lsun/reflect/CallerSensitive;"));
            }

        // A private predicate made up entirely of local computations needs no access bridge.
        private boolean usesOnlyLocals(MethodNode body)
            {
            if (!body.tryCatchBlocks.isEmpty())
                {
                return false;
                }
            for (AbstractInsnNode insn : body.instructions)
                {
                if (insn instanceof FieldInsnNode || insn instanceof MethodInsnNode || insn instanceof InvokeDynamicInsnNode
                        || insn instanceof TypeInsnNode || insn instanceof MultiANewArrayInsnNode
                        || insn instanceof LdcInsnNode ldc && !(ldc.cst instanceof Number || ldc.cst instanceof String))
                    {
                    return false;
                    }
                }
            return true;
            }

        // Preserve the foreign caller for accesses that would change meaning or lose access in the replay copy.
        private void relocate(String caller, MethodNode body, AbstractInsnNode insn, InitializerCall nested)
            {
            String owner;
            String name;
            String descriptor;
            String site;
            int opcode = insn.getOpcode();
            if (insn instanceof MethodInsnNode method)
                {
                owner = method.owner;
                name = method.name;
                descriptor = method.desc;
                if (InitializerAnalyzer.isArrayClone(method))
                    {
                    return;
                    }
                var declaration = initializerMethod(readClassMetadata(owner), method, false);
                boolean accessible = accessibleType(owner) && declaration != null && (declaration.getValue().access & ACC_PUBLIC) != 0;
                if (name.equals("<init>") || accessible && opcode != INVOKESPECIAL)
                    {
                    return;
                    }
                if (nested != null && !nested.guarded() && usesOnlyLocals(nested.method()))
                    {
                    callReplayCopy(method, nested);
                    return;
                    }
                site = opcode == INVOKESTATIC ? descriptor : "(L" + caller + ";" + descriptor.substring(1);
                if (opcode != INVOKESTATIC && opcode != INVOKESPECIAL)
                    {
                    site = "(L" + owner + ";" + descriptor.substring(1);
                    }
                }
            else if (insn instanceof FieldInsnNode field)
                {
                owner = field.owner;
                name = field.name;
                descriptor = field.desc;
                if (accessibleType(owner) && readClassMetadata(owner).fields.stream().anyMatch(f ->
                        f.name.equals(name) && f.desc.equals(descriptor) && (f.access & ACC_PUBLIC) != 0))
                    {
                    return;
                    }
                site = switch (opcode)
                    {
                    case GETFIELD -> "(L" + owner + ";)" + descriptor;
                    case PUTFIELD -> "(L" + owner + ";" + descriptor + ")V";
                    case Opcodes.GETSTATIC -> "()" + descriptor;
                    case Opcodes.PUTSTATIC -> "(" + descriptor + ")V";
                    default -> throw new IllegalStateException("Unexpected field opcode " + opcode);
                    };
                }
            else
                {
                return;
                }
            body.instructions.set(insn, new InvokeDynamicInsnNode(name, site, FOREIGN_MEMBER,
                    javaName(caller), javaName(owner), descriptor, opcode));
            }

        private MethodNode replayCopy(InitializerCall target)
            {
            MethodNode original = target.method();
            MethodNode copy = copies.get(original);
            if (copy == null)
                {
                String name = "__pofInitializer$" + original.name;
                while (findMethod(name, original.desc) != null)
                    {
                    name += "$";
                    }
                copy = new MethodNode(ACC_PRIVATE | Opcodes.ACC_SYNTHETIC
                        | (original.access & (Opcodes.ACC_SYNCHRONIZED | Opcodes.ACC_STRICT)), name, original.desc, null, null);
                MethodNode code = copy;
                original.accept(new MethodVisitor(Opcodes.ASM9)
                    {
                    @Override
                    public void visitCode()
                        {
                        mv = code;
                        super.visitCode();
                        }
                    });
                boolean foreign = !target.owner().equals(m_classNode.name);
                copies.put(original, copy);
                m_classNode.methods.add(copy);
                AbstractInsnNode[] insns = copy.instructions.toArray();
                for (int i = 0; i < insns.length; i++)
                    {
                    if (insns[i] instanceof FrameNode frame && !frame.local.isEmpty() && target.owner().equals(frame.local.get(0)))
                        {
                        frame.local.set(0, m_classNode.name);
                        }
                    InitializerCall nested = calls.get(original.instructions.get(i));
                    if (original.instructions.get(i) instanceof MethodInsnNode call && nested != null)
                        {
                        InsnList before = new InsnList();
                        boolean replaced = prepareCall(call, (MethodInsnNode) insns[i], before);
                        copy.instructions.insertBefore(insns[i], before);
                        if (replaced)
                            {
                            continue;
                            }
                        }
                    if (foreign)
                        {
                        relocate(target.owner(), copy, insns[i], nested);
                        }
                    }
                if (foreign && target.guarded() && (original.access & ACC_PUBLIC) != 0 && accessibleType(target.owner())
                        && calls.entrySet().stream().noneMatch(e -> e.getValue().method() == original && e.getKey().getOpcode() == INVOKESPECIAL))
                    {
                    preferOriginalDispatch(target, copy);
                    }
                }
            return copy;
            }

        // If every possible call resolves as inspected, the JVM can execute the complete original method.
        // Only a differing dispatch needs the relocated copy and its branch-local checks.
        private void preferOriginalDispatch(InitializerCall target, MethodNode copy)
            {
            Set<InitializerCall> guards = new java.util.LinkedHashSet<>();
            collectGuards(target.method(), guards, new HashSet<>());
            if (guards.isEmpty())
                {
                return;
                }
            InsnList prefix = new InsnList();
            LabelNode replay = new LabelNode();
            guards.forEach(call -> guard(call, prefix, replay));
            prefix.add(new VarInsnNode(ALOAD, 0));
            List<Object> locals = new ArrayList<>();
            locals.add(m_classNode.name);
            int slot = 1;
            for (Type argument : Type.getArgumentTypes(copy.desc))
                {
                prefix.add(new VarInsnNode(argument.getOpcode(ILOAD), slot));
                locals.add(switch (argument.getSort())
                    {
                    case Type.ARRAY, Type.OBJECT -> argument.getInternalName();
                    case Type.LONG               -> Opcodes.LONG;
                    case Type.DOUBLE             -> Opcodes.DOUBLE;
                    case Type.FLOAT              -> Opcodes.FLOAT;
                    default                      -> Opcodes.INTEGER;
                    });
                slot += argument.getSize();
                }
            boolean iface = (readClassMetadata(target.owner()).access & Opcodes.ACC_INTERFACE) != 0;
            prefix.add(new MethodInsnNode(iface ? INVOKEINTERFACE : INVOKEVIRTUAL, target.owner(), target.method().name, copy.desc, iface));
            prefix.add(new org.objectweb.asm.tree.InsnNode(Type.getReturnType(copy.desc).getOpcode(Opcodes.IRETURN)));
            prefix.add(replay);
            prefix.add(new FrameNode(Opcodes.F_NEW, locals.size(), locals.toArray(), 0, null));
            copy.instructions.insert(prefix);
            }

        private void guard(InitializerCall call, InsnList before, LabelNode replay)
            {
            if (call.guarded())
                {
                MethodNode guard = new MethodNode();
                guard.visitVarInsn(ALOAD, 0);
                guard.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
                guard.visitLdcInsn(javaName(call.owner()));
                guard.visitLdcInsn(call.method().name);
                guard.visitLdcInsn(call.method().desc);
                guard.visitLdcInsn(call.method().access);
                String signature = "(Ljava/lang/Object;Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)";
                guard.visitMethodInsn(INVOKESTATIC, "com/tangosol/io/pof/PofHelper",
                        replay == null ? "verifyInitializerDispatch" : "isInitializerDispatchVerified",
                        signature + (replay == null ? "V" : "Z"), false);
                before.add(guard.instructions);
                if (replay != null)
                    {
                    before.add(new JumpInsnNode(Opcodes.IFEQ, replay));
                    }
                }
            }

        private final Set<String> initialized = new HashSet<>();
        private final Set<String> defaultInterfaces = new HashSet<>();
        private final Map<MethodNode, Set<InitializerAnalyzer.Invocation>> checked = new HashMap<>();
        private final Map<AbstractInsnNode, InitializerCall> calls = new HashMap<>();
        private final Map<MethodNode, MethodNode> copies = new HashMap<>();
        }

    /**
     * Verify read-only calls on possibly restored objects without trusting a
     * method name. Every reachable callee must have fixed dispatch and no
     * field or array stores.
     */
    private boolean isReadOnly(MethodInsnNode call, Set<MethodNode> seen)
        {
        if (InitializerAnalyzer.isArrayClone(call))
            {
            return true;
            }
        ClassNode type = m_classNode.name.equals(call.owner) ? m_classNode : readClassMetadata(call.owner);
        var resolved = initializerMethod(type, call, false);
        if (resolved == null)
            {
            return false;
            }
        MethodNode body = resolved.getValue();
        if ((body.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0
                || call.getOpcode() != INVOKESTATIC && call.getOpcode() != INVOKESPECIAL
                        && (body.access & (Opcodes.ACC_FINAL | ACC_PRIVATE)) == 0 && (type.access & Opcodes.ACC_FINAL) == 0)
            {
            return false;
            }
        if (seen.add(body))
            {
            for (AbstractInsnNode insn : body.instructions)
                {
                int op = insn.getOpcode();
                if (op == PUTFIELD || op == Opcodes.PUTSTATIC || op >= Opcodes.IASTORE && op <= Opcodes.SASTORE
                        || op == Opcodes.INVOKEDYNAMIC || insn instanceof MethodInsnNode nested && !isReadOnly(nested, seen))
                    {
                    return false;
                    }
                }
            }
        return true;
        }

    private Map.Entry<String, MethodNode> initializerMethod(ClassNode start, MethodInsnNode call, boolean virtual)
        {
        Set<String> interfaces = new HashSet<>();
        for (ClassNode type = start; type != null; type = type.superName == null ? null : readClassMetadata(type.superName))
            {
            MethodNode method = findMethod(type, call.name, call.desc);
            if (method != null && (!virtual || (method.access & (ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0))
                {
                return Map.entry(type.name, method);
                }
            interfaces.addAll(type.interfaces);
            }
        return interfaceDefault(interfaces, call.name, call.desc);
        }

    private IllegalArgumentException constructorError(String sReason)
        {
        return new IllegalArgumentException("Cannot generate PofReader constructor for " + javaName(m_classNode.name)
                + ": " + sReason + "; provide an explicit constructor taking PofReader");
        }

    /**
     * Ensure that the instrumented class has a {@link EvolvableObject#getEvolvable(int)} method.
     *
     * @param fDelegateToSuper  whether to delegate to super class if necessary
     * @param evolvable         backing field for {@code Evolvable}
     */
    @SuppressWarnings("Duplicates")
    private void implementGetEvolvable(boolean fDelegateToSuper, FieldNode evolvable)
        {
        MethodNode mn = new MethodNode(ACC_PUBLIC, "getEvolvable",
                            "(I)Lcom/tangosol/io/Evolvable;", null, null);
        addAnnotation(mn, JSONB_TRANSIENT);

        mn.visitCode();
        Label delegate = new Label();
        mn.visitVarInsn(ILOAD, 1);
        mn.visitLdcInsn(m_type.getId());
        mn.visitJumpInsn(IF_ICMPNE, delegate);
        mn.visitVarInsn(ALOAD, 0);
        mn.visitFieldInsn(GETFIELD, m_classNode.name, evolvable.name, evolvable.desc);
        Label l0 = new Label();
        mn.visitJumpInsn(IFNONNULL, l0);
        mn.visitVarInsn(ALOAD, 0);
        mn.visitTypeInsn(NEW, "com/tangosol/io/SimpleEvolvable");
        mn.visitInsn(DUP);
        mn.visitLdcInsn(m_type.getVersion());
        mn.visitMethodInsn(INVOKESPECIAL, "com/tangosol/io/SimpleEvolvable",
                           "<init>", "(I)V", false);
        mn.visitFieldInsn(PUTFIELD, m_classNode.name, evolvable.name, evolvable.desc);
        mn.visitLabel(l0);
        mn.visitFrame(F_SAME, 0, null, 0, null);
        mn.visitVarInsn(ALOAD, 0);
        mn.visitFieldInsn(GETFIELD, m_classNode.name, evolvable.name, evolvable.desc);
        mn.visitInsn(ARETURN);

        mn.visitLabel(delegate);
        mn.visitFrame(F_SAME, 0, null, 0, null);
        if (fDelegateToSuper)
            {
            mn.visitVarInsn(ALOAD, 0);
            mn.visitVarInsn(ILOAD, 1);
            invokeSuperDelegate(mn, "getEvolvable", "(I)Lcom/tangosol/io/Evolvable;");
            }
        else
            {
            mn.visitVarInsn(ALOAD, 0);
            mn.visitMethodInsn(INVOKEVIRTUAL, m_classNode.name, "getEvolvableHolder",
                               "()Lcom/tangosol/io/pof/EvolvableHolder;", false);
            mn.visitVarInsn(ILOAD, 1);
            mn.visitMethodInsn(INVOKESTATIC, "java/lang/Integer", "valueOf",
                               "(I)Ljava/lang/Integer;", false);
            mn.visitMethodInsn(INVOKEVIRTUAL,
                               "com/tangosol/io/pof/EvolvableHolder",
                               "get",
                               "(Ljava/lang/Integer;)Lcom/tangosol/io/Evolvable;", false);
            }
        mn.visitInsn(ARETURN);
        mn.visitMaxs(0, 0);
        mn.visitEnd();

        if (!hasMethod(mn))
            {
            m_classNode.methods.add(mn);
            }
        m_log.debug("Implemented method: " + mn.name);
        }

    /**
     * Ensure that the instrumented class has a {@link EvolvableObject#getEvolvableHolder()} method.
     *
     * @param holder  backing field for {@code EvolvableHolder}
     */
    @SuppressWarnings("Duplicates")
    private void implementGetEvolvableHolder(FieldNode holder)
        {
        MethodNode mn = new MethodNode(ACC_PUBLIC, "getEvolvableHolder",
                            "()Lcom/tangosol/io/pof/EvolvableHolder;", null,
                            null);
        addAnnotation(mn, JSONB_TRANSIENT);

        mn.visitCode();
        mn.visitVarInsn(ALOAD, 0);
        mn.visitFieldInsn(GETFIELD, m_classNode.name, holder.name, holder.desc);
        Label l0 = new Label();
        mn.visitJumpInsn(IFNONNULL, l0);
        mn.visitVarInsn(ALOAD, 0);
        mn.visitTypeInsn(NEW, "com/tangosol/io/pof/EvolvableHolder");
        mn.visitInsn(DUP);
        mn.visitMethodInsn(INVOKESPECIAL, "com/tangosol/io/pof/EvolvableHolder",
                           "<init>", "()V", false);
        mn.visitFieldInsn(PUTFIELD, m_classNode.name, holder.name, holder.desc);
        mn.visitLabel(l0);
        mn.visitFrame(F_SAME, 0, null, 0, null);
        mn.visitVarInsn(ALOAD, 0);
        mn.visitFieldInsn(GETFIELD, m_classNode.name, holder.name, holder.desc);
        mn.visitInsn(ARETURN);
        mn.visitMaxs(0, 0);
        mn.visitEnd();

        if (!hasMethod(mn))
            {
            m_classNode.methods.add(mn);
            }
        m_log.debug("Implemented method: " + mn.name);
        }

    /**
     * Ensure that the instrumented class has a {@link PortableObject#writeExternal(PofWriter)} method.
     */
    @SuppressWarnings("Duplicates")
    private void implementWriteExternal()
        {
        MethodNode mn = new MethodNode(ACC_PUBLIC, "writeExternal",
                                       "(Lcom/tangosol/io/pof/PofWriter;)V",
                                       null,
                                       new String[] {"java/io/IOException"});
        mn.visitCode();

        Label l0 = new Label();
        Label l1 = new Label();

        boolean fDelegateToSuper = isPofType(m_classNode.superName);

        mn.visitVarInsn(ALOAD, 1);
        mn.visitMethodInsn(INVOKEINTERFACE, "com/tangosol/io/pof/PofWriter",
                           "getUserTypeId", "()I", true);

        mn.visitLdcInsn(m_type.getId());
        mn.visitJumpInsn(IF_ICMPNE, l0);

        int cPofFields = 0;

        for (int version : m_mapProperties.keySet())
            {
            SortedSet<PofProperty> properties = m_mapProperties.get(version);
            for (PofProperty property : properties)
                {
                FieldNode field = field(property);

                if ((field.access & Opcodes.ACC_STATIC) != 0 || (field.access & Opcodes.ACC_TRANSIENT) != 0)
                    {
                    // skip static or transient fields
                    continue;
                    }

                // set the POF index only after we know we are processing this field
                int nPofIndex = cPofFields++;
                addPofIndex(field, nPofIndex);

                Type type = Type.getType(field.desc);

                if (isDebugEnabled())
                    {
                    mn.visitLdcInsn("writing attribute " + nPofIndex +
                                    " (" + property.getName() + ") to POF stream");
                    mn.visitMethodInsn(INVOKESTATIC,
                                       "com/tangosol/io/pof/generator/DebugLogger", "log",
                                       "(Ljava/lang/String;)V", false);
                    }
                mn.visitVarInsn(ALOAD, 1);
                mn.visitLdcInsn(nPofIndex);
                mn.visitVarInsn(ALOAD, 0);
                mn.visitFieldInsn(GETFIELD, m_classNode.name, field.name, field.desc);

                // push raw encoding flag on stack if the array type supports it
                if (isRawEncodingSupported(type))
                    {
                    if (property.isArray())
                        {
                        PofArray pofArray = property.asArray();
                        mn.visitLdcInsn(pofArray.isUseRawEncoding());
                        }
                    else
                        {
                        mn.visitLdcInsn(false);
                        }
                    }
                
                WriteMethod writeMethod = getWriteMethod(property, type);
                writeMethod.pushUniformTypes(mn);
                mn.visitMethodInsn(INVOKEINTERFACE,
                                   "com/tangosol/io/pof/PofWriter",
                                   writeMethod.getName(),
                                   writeMethod.getDescriptor(), true);
                }
            }

        if (fDelegateToSuper)
            {
            mn.visitJumpInsn(GOTO, l1);
            }
        mn.visitLabel(l0);
        mn.visitFrame(F_SAME, 0, null, 0, null);

        if (fDelegateToSuper)
            {
            mn.visitVarInsn(ALOAD, 0);
            mn.visitVarInsn(ALOAD, 1);
            invokeSuperDelegate(mn, "writeExternal", "(Lcom/tangosol/io/pof/PofWriter;)V");
            mn.visitLabel(l1);
            mn.visitFrame(F_SAME, 0, null, 0, null);
            }

        mn.visitInsn(RETURN);
        mn.visitMaxs(0, 0);
        mn.visitEnd();

        if (!hasMethod(mn))
            {
            m_classNode.methods.add(mn);
            }
        m_log.debug("Implemented method: " + mn.name);
        }

    /**
     * Return {@code true} if the specified type represents an array type that
     * supports raw encoding.
     *
     * @param type  the array type to check
     *
     * @return {@code true} if the specified type represents an array type that
     *         supports raw encoding
     */
    private boolean isRawEncodingSupported(Type type)
        {
        return type.getSort() == Type.ARRAY &&
               RAW_ENCODING_TYPES.contains(type.getElementType().getSort());
        }

    // ---- static entry points ---------------------------------------------

    /**
     * Instrument the classes in the specified directory.
     *
     * @param classDir  the directory containing the classes to instrument
     * @param schema    the {@link Schema} to use
     *
     * @throws IOException  if an error occurs
     */
    public static void instrumentClasses(File classDir, Schema schema)
            throws IOException
        {
        instrumentClasses(classDir, schema, false, new ConsoleLogger());
        }

    /**
     * Instrument the classes in the specified directory.
     *
     * @param classDir  the directory containing the classes to instrument
     * @param schema    the {@link Schema} to use
     * @param fDebug    {@code true} to include debug instrumentation
     * @param logger    the {@link Logger} to use
     *
     * @throws IOException  if an error occurs
     */
    public static void instrumentClasses(File classDir, Schema schema, boolean fDebug, Logger logger)
            throws IOException
        {
        instrumentClasses(classDir, schema, fDebug, logger, Collections.emptyList());
        }

    /**
     * Instrument classes with the application classpath available for constructor validation.
     *
     * @param classDir   the directory containing the classes to instrument
     * @param schema     the schema to use
     * @param fDebug     whether to include debug instrumentation
     * @param logger     the logger
     * @param classPath  application dependency directories and jars
     * @throws IOException if a class file cannot be read or written
     * @since 26.10
     */
    public static void instrumentClasses(File classDir, Schema schema, boolean fDebug, Logger logger,
                                         List<File> classPath) throws IOException
        {
        instrumentClasses(classDir, schema, fDebug, logger, classPath, List.of());
        }

    /**
     * Instrument classes with their dependencies and the Java sources used to compile them.
     *
     * @param classDir   directory containing the classes to instrument
     * @param schema     the schema to use
     * @param fDebug     whether to include debug instrumentation
     * @param logger     the logger
     * @param classPath  application dependency directories and jars
     * @param sources    source directories or compilation units
     * @throws IOException if a class file cannot be read or written
     * @since 26.10
     */
    public static void instrumentClasses(File classDir, Schema schema, boolean fDebug, Logger logger,
                                         List<File> classPath, List<File> sources) throws IOException
        {
        List<File> paths = new ArrayList<>();
        paths.add(classDir);
        paths.addAll(classPath);
        Predicate<String> willInstrument = name -> classFile(classDir, name).isFile();
        instrumentClassesInternal(classDir, schema, fDebug, logger, paths, sources, willInstrument);
        }

    private static void instrumentClassesInternal(File classDir, Schema schema, boolean fDebug, Logger logger,
                                                   List<File> classPath, List<File> sources,
                                                   Predicate<String> willInstrument) throws IOException
        {
        if (!classDir.exists())
            {
            throw new IllegalArgumentException(
                    "Specified path [" + classDir.getAbsolutePath()
                    + "] does not exist");
            }
        if (!classDir.isDirectory())
            {
            throw new IllegalArgumentException(
                    "Specified path [" + classDir.getAbsolutePath()
                    + "] is not a directory");
            }

        File[] files = classDir.listFiles();
        if (files != null)
            {
            for (File file : files)
                {
                if (file.isDirectory())
                    {
                    instrumentClassesInternal(file, schema, fDebug, logger, classPath, sources, willInstrument);
                    }
                else if (file.getName().endsWith(".class"))
                    {
                    PortableTypeGenerator gen;

                    try (FileInputStream in = new FileInputStream(file))
                        {
                        gen = new PortableTypeGenerator(schema, in, fDebug, logger);
                        gen.m_listClassPath = classPath;
                        gen.m_listSources = sources;
                        }

                    if (gen.instrumentClass(willInstrument))
                        {
                        try (FileOutputStream out = new FileOutputStream(file))
                            {
                            gen.writeClass(out);
                            out.flush();
                            }
                         }
                    }
                }
            }
        }

    /**
     * Instrument a class to add POF functionality.
     *
     * @param fileClass   the location of the class file
     * @param abByteCode  the class byte-code to instrument
     * @param nOffset     the offset into the byte array of the start of the byte code
     * @param nLen        the length of the byte code
     * @param properties  the {@link Properties} controlling code generation
     *
     * @return  the instrumented byte code or null if the class was not instrumented
     */
    // NOTE: This method is called via reflection from the IdeaPofGenerator class
    // so any changes to the method signature must be changed there too
    public static byte[] instrumentClass(File       fileClass,
                                         byte[]     abByteCode,
                                         int        nOffset,
                                         int        nLen,
                                         Properties properties)
        {
        return instrumentClass(fileClass, abByteCode, nOffset, nLen, properties, Collections.emptyMap());
        }

    /**
     * Instrument a class to add POF functionality.
     *
     * @param fileClass   the location of the class file
     * @param abByteCode  the class byte-code to instrument
     * @param nOffset     the offset into the byte array of the start of the byte code
     * @param nLen        the length of the byte code
     * @param properties  the {@link Properties} controlling code generation
     * @param env         extra parameters for code generation, including optional
     *                    {@code sources} (a list of Java source files or directories)
     *                    and {@code scheduledClasses} (the set of binary class names
     *                    the caller will instrument in this batch)
     *
     * @return  the instrumented byte code or null if the class was not instrumented
     */
    // NOTE: This method is called via reflection from the IdeaPofGenerator class
    // so any changes to the method signature must be changed there too
    public static byte[] instrumentClass(File           fileClass,
                                         byte[]         abByteCode,
                                         int            nOffset,
                                         int            nLen,
                                         Properties     properties,
                                         Map<String, ?> env)
        {
        Schema schema = (Schema) env.get("schema");

        if (schema == null)
            {
            schema = createSchema(fileClass, env);
            }

        boolean fDebug = Boolean.parseBoolean(properties.getProperty("debug", "false"));

        PortableTypeGenerator generator = new PortableTypeGenerator(schema,
                                                                    abByteCode,
                                                                    nOffset,
                                                                    nLen,
                                                                    fDebug,
                                                                    new NullLogger());
        List<File> classPath = new ArrayList<>();
        File classRoot = classRoot(fileClass, generator.m_classNode.name);
        classPath.add(classRoot);
        List<File> libraries = (List<File>) env.get("libs");
        if (libraries != null)
            {
            classPath.addAll(libraries);
            }
        generator.m_listClassPath = classPath;
        List<File> sources = (List<File>) env.get("sources");
        if (sources != null)
            {
            generator.setJavaSources(sources);
            }

        Set<String> scheduled = (Set<String>) env.get("scheduledClasses");
        if (generator.instrumentClass(scheduled == null ? name -> false : scheduled::contains))
            {
            return generator.getClassBytes();
            }

        return null;
        }

    private static File classRoot(File fileClass, String internalName)
        {
        File root = fileClass.getAbsoluteFile();
        for (String ignored : internalName.split("/"))
            {
            root = root.getParentFile();
            }
        return root;
        }

    private static File classFile(File root, String name)
        {
        return new File(root, name.replace('.', '/') + ".class");
        }

    /**
     * Create schema for a single class file.
     *
     * @param fileClass  class file to create schema for
     * @param env        environment variables
     *
     * @return a generated schema
     */
    // NOTE: This method is called via reflection from the IdeaPofGenerator class
    // so any changes to the method signature must be changed there too
    public static Schema createSchema(File fileClass, Map<String, ?> env)
        {
        ClassFileSchemaSource schemaSource = new ClassFileSchemaSource()
                .withClassFile(fileClass)
                .withTypeFilter(hasAnnotation(PortableType.class))
                .withMissingPropertiesAsObject();

        File file = fileClass;
        while (file.isFile())
            {
            try (InputStream in = new FileInputStream(file))
                {
                ClassNode node = new ClassNode();
                new ClassReaderInternal(in).accept(node, ClassReader.SKIP_CODE);
                if (node.superName == null)
                    {
                    break;
                    }
                file = classFile(classRoot(file, node.name), node.superName);
                if (file.isFile())
                    {
                    schemaSource.withClassFile(file);
                    }
                }
            catch (IOException e)
                {
                throw new IllegalArgumentException("Cannot read " + file, e);
                }
            }

        List<File> listLibs = (List<File>) env.get("libs");

        if (listLibs != null)
            {
            listLibs.stream()
                    .filter(f -> f.isFile() && f.getName().endsWith(".jar"))
                    .forEach(schemaSource::withClassesFromJarFile);

            listLibs.stream()
                    .filter(File::isDirectory)
                    .forEach(schemaSource::withClassesFromDirectory);
            }

        return new SchemaBuilder()
                .addSchemaSource(schemaSource)
                .build();
    }

    // ---- command line utility implementation -----------------------------------------------------------------------

    /**
     * Main method which allows users to run PortableTypeGenerator from
     * the command line.
     *
     * @param args  the class directory, optionally followed by {@code -debug} and
     *              {@code --source-path} with platform-separated Java source roots
     *
     * @throws Exception if an error occurs
     */
    public static void main(String[] args)
            throws Exception
        {
        if (args.length < 1)
            {
            System.out.println("Usage: PortableTypeGenerator <classDir> [-debug] [--source-path <path>]");
            System.exit(0);
            }

        File classDir = new File(args[0]);
        boolean fDebug = false;
        List<File> sources = new ArrayList<>();
        for (int i = 1; i < args.length; i++)
            {
            if ("-debug".equals(args[i]))
                {
                fDebug = true;
                }
            else if ("--source-path".equals(args[i]) && i + 1 < args.length)
                {
                for (String root : args[++i].split(java.util.regex.Pattern.quote(File.pathSeparator)))
                    {
                    sources.add(new File(root));
                    }
                }
            else
                {
                throw new IllegalArgumentException("Invalid generator option: " + args[i]);
                }
            }

        Schema schema = new SchemaBuilder()
                .addSchemaSource(new ClassFileSchemaSource().withClassesFromDirectory(classDir))
                .build();
        instrumentClasses(classDir, schema, fDebug, new ConsoleLogger(), List.of(), sources);
        }

    // ----- inner class: ReadMethod ----------------------------------------

    /**
     * A {@link Method} implementation representing
     * a read method from {@link PofReader}.
     */
    private static class ReadMethod
            extends Method
        {
        /**
         * Create a new {@link ReadMethod}.
         *
         * @param name  the method's name.
         * @param desc  the method's descriptor.
         */
        ReadMethod(String name, String desc)
            {
            super(name, desc);
            }

        /**
         * Create template instance to read values from the POF stream into.
         *
         * @param mn        read method to create template instance in
         * @param property  POF property to create template for
         * @param type      property type
         */
        public void createTemplate(MethodNode mn, PofProperty property, Type type)
            {
            }
        }

    // ----- inner class: WriteMethod ---------------------------------------

    /**
     * A {@link Method} implementation representing
     * a write method from {@link PofWriter}.
     */
    private static class WriteMethod
            extends Method
        {
        /**
         * Create a new {@link WriteMethod}.
         *
         * @param name  the method's name.
         * @param desc  the method's descriptor.
         */
        WriteMethod(String name, String desc)
            {
            super(name, desc);
            }

        /**
         * Push the type of uniform collection/array elements or map keys
         * and values when using uniform POF encoding.
         *
         * @param mn  write method to add uniform type(s) to
         */
        public void pushUniformTypes(MethodNode mn)
            {
            }
        }

    // ----- inner class: CollectionReadMethod ------------------------------

    /**
     * A {@link ReadMethod} implementation for reading a collection.
     */
    private class CollectionReadMethod
            extends ReadMethod
        {
        CollectionReadMethod()
            {
            this("readCollection",
                 "(ILjava/util/Collection;)Ljava/util/Collection;");
            }

        CollectionReadMethod(String name, String desc)
            {
            super(name, desc);
            }

        @Override
        public void createTemplate(MethodNode mn, PofProperty property, Type type)
            {
            Type clazz = getCollectionType(property);
            if (clazz.equals(Type.getType(Object.class)))
                {
                clazz = getDefaultClass(property, type);
                }
            mn.visitLdcInsn(clazz);
            mn.visitMethodInsn(INVOKESTATIC,
                               Type.getInternalName(AsmUtils.class),
                               "createInstance",
                               "(Ljava/lang/Class;)Ljava/lang/Object;",
                               false);
            }

        protected Type getCollectionType(PofProperty property)
            {
            PofCollection col = property.asCollection();
            return type(col.getCollectionClass());
            }

        protected Type getDefaultClass(PofProperty property, Type type)
            {
            if (property.isSet())
                {
                return Type.getType(HashSet.class);
                }
            if (property.isList())
                {
                return Type.getType(ArrayList.class);
                }
            if (property.isMap())
                {
                return Type.getType(HashMap.class);
                }
            throw new IllegalStateException(
                    "Property " + m_classNode.name + "." + property.getName()
                    + " must have explicitly defined class or factory");
            }
        }

    // ----- inner class: CollectionWriteMethod -----------------------------

    /**
     * A {@link WriteMethod} implementation for writing a collection.
     */
    private static class CollectionWriteMethod
            extends WriteMethod
        {
        private Type m_elementClass;

        CollectionWriteMethod(Type elementClass)
            {
            this("writeCollection", createDescriptor(elementClass), elementClass);
            }

        CollectionWriteMethod(String name, String desc, Type elementClass)
            {
            super(name, desc);
            m_elementClass = elementClass;
            }

        private static String createDescriptor(Type elementClass)
            {
            String desc = "(ILjava/util/Collection;";
            if (isUniform(elementClass))
                {
                desc += "Ljava/lang/Class;";
                }
            return desc + ")V";
            }

        static boolean isUniform(Type elementClass)
            {
            return !OBJECT_TYPE.equals(elementClass);
            }

        @Override
        public void pushUniformTypes(MethodNode mn)
            {
            if (isUniform(m_elementClass))
                {
                mn.visitLdcInsn(m_elementClass);
                }
            }
        }

    // ----- inner class: MapReadMethod -------------------------------------

    /**
     * A {@link ReadMethod} implementation for reading a map.
     */
    private class MapReadMethod
            extends CollectionReadMethod
        {
        MapReadMethod()
            {
            super("readMap", "(ILjava/util/Map;)Ljava/util/Map;");
            }

        protected Type getCollectionType(PofProperty property)
            {
            PofMap map = property.asMap();
            return type(map.getMapClass());
            }
        }

    // ----- inner class: MapWriteMethod ------------------------------------

    /**
     * A {@link WriteMethod} implementation for writing a map.
     */
    private static class MapWriteMethod
            extends WriteMethod
        {
        private Type m_keyClass;
        private Type m_valueClass;

        MapWriteMethod(Type keyClass, Type valueClass)
            {
            super("writeMap", createDescriptor(keyClass, valueClass));
            m_keyClass = keyClass;
            m_valueClass = valueClass;
            }

        private static String createDescriptor(Type keyClass, Type valueClass)
            {
            String desc = "(ILjava/util/Map;";
            if (isUniform(keyClass))
                {
                desc += "Ljava/lang/Class;";
                if (isUniform(valueClass))
                    {
                    desc += "Ljava/lang/Class;";
                    }
                }
            return desc + ")V";
            }

        static boolean isUniform(Type elementClass)
            {
            return !OBJECT_TYPE.equals(elementClass);
            }

        @Override
        public void pushUniformTypes(MethodNode mn)
            {
            if (isUniform(m_keyClass))
                {
                mn.visitLdcInsn(m_keyClass);
                if (isUniform(m_valueClass))
                    {
                    mn.visitLdcInsn(m_valueClass);
                    }
                }
            }
        }

    // ----- inner class: ObjectArrayReadMethod -----------------------------

    /**
     * A {@link ReadMethod} implementation for reading an object array.
     */
    private static class ObjectArrayReadMethod
            extends ReadMethod
        {
        ObjectArrayReadMethod()
            {
            super("readObjectArray", "(I[Ljava/lang/Object;)[Ljava/lang/Object;");
            }

        @Override
        public void createTemplate(MethodNode mn, PofProperty field, Type type)
            {
            mn.visitInsn(ICONST_0);
            mn.visitTypeInsn(ANEWARRAY, type.getElementType().getInternalName());
            }
        }

    // ----- inner class: ObjectArrayWriteMethod ----------------------------

    /**
     * A {@link WriteMethod} implementation for writing an object array.
     */
    private static class ObjectArrayWriteMethod
            extends CollectionWriteMethod
        {
        ObjectArrayWriteMethod(Type elementClass)
            {
            super("writeObjectArray", createDescriptor(elementClass), elementClass);
            }

        private static String createDescriptor(Type elementClass)
            {
            String desc = "(I[Ljava/lang/Object;";
            if (isUniform(elementClass))
                {
                desc += "Ljava/lang/Class;";
                }
            return desc + ")V";
            }
        }

    // ----- inner class: ConsoleLogger -------------------------------------

    /**
     * A logger used by the {@link PortableTypeGenerator}.
     */
    public interface Logger
        {
        /**
         * Write a log message at debug level.
         *
         * @param message  the message to write
         */
        void debug(String message);

        /**
         * Write a log message at info level.
         *
         * @param message  the message to write
         */
        void info(String message);
        }

    // ----- inner class: NullLogger ----------------------------------------

    /**
     * A {@link Logger} implementation that does not log anything.
     */
    public static class NullLogger
            implements Logger
        {
        @Override
        public void debug(String message)
            {
            }

        @Override
        public void info(String message)
            {
            }
        }

    // ----- inner class: CoherenceLogger -------------------------------------

    /**
     * A {@link Logger} implementation that logs using the Coherence
     * {@link com.oracle.coherence.common.base.Logger}.
     */
    public static class CoherenceLogger
                implements Logger
        {
        @Override
        public void debug(String message)
            {
            com.oracle.coherence.common.base.Logger.finer(message);
            }

        @Override
        public void info(String message)
            {
            com.oracle.coherence.common.base.Logger.info(message);
            }
        }

    // ----- inner class: ConsoleLogger -------------------------------------

    /**
     * A {@link Logger} implementation that logs to the console.
     */
    public static class ConsoleLogger
            implements Logger
        {
        @Override
        public void debug(String message)
            {
            System.out.println("[DEBUG] " + message);
            }

        @Override
        public void info(String message)
            {
            System.out.println("[INFO] " + message);
            }
        }

    // ----- inner class: JavaLogger ----------------------------------------

    /**
     * A {@link Logger} implementation that logs to the Java logger.
     */
    public static class JavaLogger
            implements Logger
        {
        @Override
        public void debug(String message)
            {
            LOG.fine(message);
            }

        @Override
        public void info(String message)
            {
            LOG.info(message);
            }

        // ---- constants ---------------------------------------------------

        /**
         * The logger object to use.
         */
        private static final java.util.logging.Logger LOG =
                java.util.logging.Logger.getLogger(PortableTypeGenerator.class.getName());
        }

    // ---- helpers ---------------------------------------------------------

    /**
     * Add calculated type ID to @PortableType annotation if not present.
     */
    private void ensureTypeId()
        {
        AnnotationNode pt = getAnnotation(m_classNode, PortableType.class);
        if (pt.values == null)
            {
            pt.values = new ArrayList<>();
            }
        int nIdxId = pt.values.indexOf("id");
        if (nIdxId == -1)
            {
            pt.values.add("id");
            pt.values.add(m_type.getId());
            }
        }

    /**
     * Populate map of fields, keyed by name.
     */
    private void populateFieldMap()
        {
        List<FieldNode> fields = m_classNode.fields;
        m_mapFields = new HashMap<>(fields.size());
        for (FieldNode fn : fields)
            {
            m_mapFields.put(fn.name, fn);
            }
        }

    /**
     * Populate property map, sorting them in the process first by class version
     * and then by explicit or implicit property order.
     */
    private void populatePropertyMap()
        {
        int count = 0;
        for (PofProperty p : m_type.getProperties())
            {
            addProperty(p.getSince(), p);
            count++;
            }
        m_log.debug("Found " + count + " properties across " + m_mapProperties.size() + " class version(s)");
        }

    /**
     * Add single property to the property map.
     *
     * @param version   class version property was added in
     * @param property  property to add
     */
    private void addProperty(int version, PofProperty property)
        {
        SortedSet<PofProperty> properties = m_mapProperties.computeIfAbsent(version, k -> new TreeSet<>());
        properties.add(property);
        }

    /**
     * Return true if the specified class is a {@code PofType}.
     *
     * @param sInternalName  internal name of the class to check
     *
     * @return true if the specified class is a {@code PofType}
     */
    private boolean isPofType(String sInternalName)
        {
        com.oracle.coherence.common.schema.Type type = m_schema.findTypeByJavaName(javaName(sInternalName));
        PofType pofType = type == null ? null : (PofType) type.getExtension(PofType.class);
        return pofType != null && pofType.getId() > 0;
        }

    /**
     * Return field node for the specified name.
     *
     * @param name  field name
     *
     * @return field with the specified name; {@code null} if not present
     */
    private FieldNode field(String name)
        {
        return m_mapFields.get(name);
        }

    /**
     * Return backing field node for the specified property.
     *
     * @param property  property to get the backing field for
     *
     * @return backing field for the specified property; {@code null} if not present
     */
    private FieldNode field(Property property)
        {
        return field(property.getName());
        }

    /**
     * Return Type instance for the specified Java class name.
     *
     * @param sJavaName  Java class name
     *
     * @return ASM Type for the specified Java class name
     */
    private static Type type(String sJavaName)
        {
        return sJavaName == null ? OBJECT_TYPE : Type.getType("L" + internalName(sJavaName) + ";");
        }

    /**
     * Determine whether the class being instrumented is an {@link Enum}.
     *
     * @return  {@code true} if the class being instrumented is an {@link Enum}
     */
    private boolean isEnum()
        {
        return (m_classNode.access & ACC_ENUM) == ACC_ENUM;
        }

    /**
     * Determine whether the class has already been instrumented.
     *
     * @return  {@code true} if the class has already been instrumented
     */
    private boolean isInstrumented()
        {
        return AsmUtils.hasAnnotation(m_classNode, Instrumented.class);
        }

    /**
     * Find method with the specified name and description.
     *
     * @param sName  method name
     * @param sDesc  method description
     *
     * @return method with the specified name and description, or {@code null}
     *         if such a method doesn't exist
     */
    @SuppressWarnings("SameParameterValue")
    private MethodNode findMethod(String sName, String sDesc)
        {
        return findMethod(m_classNode, sName, sDesc);
        }

    private static MethodNode findMethod(ClassNode owner, String sName, String sDesc)
        {
        for (MethodNode node : owner.methods)
            {
            if (node.name.equals(sName) && node.desc.equals(sDesc))
                {
                return node;
                }
            }
        return null;
        }

    /**
     * Return {@code true} if the instrumented class contains a method with
     * the same signature as the specified method.
     *
     * @param mn  method to look for
     *
     * @return {@code true} if the instrumented class contains a method with
     *         the same signature as the specified method; {@code false} otherwise
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    private boolean hasMethod(MethodNode mn)
        {
        for (MethodNode node : m_classNode.methods)
            {
            if (mn.name.equals(node.name) && mn.desc.equals(node.desc))
                {
                return true;
                }
            }
        return false;
        }

    /**
     * Return {@code true} if debug output is enabled.
     *
     * @return {@code true} if debug output is enabled; {@code false} otherwise
     */
    private boolean isDebugEnabled()
        {
        return m_fDebug;
        }

    /**
     * Add {@link PofIndex} annotation to backing field.
     *
     * @param fn      backing field to add the annotation to
     * @param nIndex  POF index value to define within the annotation
     */
    protected void addPofIndex(FieldNode fn, int nIndex)
        {
        AnnotationNode an = new AnnotationNode(Type.getDescriptor(PofIndex.class));
        an.values = Arrays.asList("value", nIndex);
        addAnnotation(fn, an);
        }

    /**
     * Return {@link ReadMethod} for the specified property.
     *
     * @param property  the property to create a read method for
     * @param type      the type of the property
     *
     * @return read method for the specified property
     */
    private ReadMethod getReadMethod(PofProperty property, Type type)
        {
        switch (type.getSort())
            {
            case Type.BOOLEAN:
                return new ReadMethod("readBoolean", "(I)Z");
            case Type.BYTE:
                return new ReadMethod("readByte", "(I)B");
            case Type.CHAR:
                return new ReadMethod("readChar", "(I)C");
            case Type.SHORT:
                return new ReadMethod("readShort", "(I)S");
            case Type.INT:
                return new ReadMethod("readInt", "(I)I");
            case Type.LONG:
                return new ReadMethod("readLong", "(I)J");
            case Type.FLOAT:
                return new ReadMethod("readFloat", "(I)F");
            case Type.DOUBLE:
                return new ReadMethod("readDouble", "(I)D");

            case Type.ARRAY:
                if ("[Z".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readBooleanArray", "(I)[Z");
                    }
                if ("[B".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readByteArray", "(I)[B");
                    }
                if ("[C".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readCharArray", "(I)[C");
                    }
                if ("[S".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readShortArray", "(I)[S");
                    }
                if ("[I".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readIntArray", "(I)[I");
                    }
                if ("[J".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readLongArrayOrDefault", "(I)[J");
                    }
                if ("[F".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readFloatArray", "(I)[F");
                    }
                if ("[D".equals(type.getDescriptor()))
                    {
                    return new ReadMethod(
                            "readDoubleArray", "(I)[D");
                    }
                return new ObjectArrayReadMethod();

            default:
                String sClassName = type.getClassName();
                if (sClassName.equals(String.class.getName()))
                    {
                    return new ReadMethod("readString", "(I)Ljava/lang/String;");
                    }
                if (sClassName.equals(Date.class.getName()))
                    {
                    return new ReadMethod("readDate", "(I)Ljava/util/Date;");
                    }
                if (sClassName.equals(LocalDate.class.getName()))
                    {
                    return new ReadMethod("readLocalDate", "(I)Ljava/time/LocalDate;");
                    }
                if (sClassName.equals(LocalDateTime.class.getName()))
                    {
                    return new ReadMethod("readLocalDateTime", "(I)Ljava/time/LocalDateTime;");
                    }
                if (sClassName.equals(LocalTime.class.getName()))
                    {
                    return new ReadMethod("readLocalTime", "(I)Ljava/time/LocalTime;");
                    }
                if (sClassName.equals(OffsetDateTime.class.getName()))
                    {
                    return new ReadMethod("readOffsetDateTime", "(I)Ljava/time/OffsetDateTime;");
                    }
                if (sClassName.equals(OffsetTime.class.getName()))
                    {
                    return new ReadMethod("readOffsetTime", "(I)Ljava/time/OffsetTime;");
                    }
                if (sClassName.equals(ZonedDateTime.class.getName()))
                    {
                    return new ReadMethod("readZonedDateTime", "(I)Ljava/time/ZonedDateTime;");
                    }
                if (sClassName.equals(RawDate.class.getName()))
                    {
                    return new ReadMethod("readRawDate", "(I)Lcom/tangosol/io/pof/RawDate;");
                    }
                if (sClassName.equals(RawDateTime.class.getName()))
                    {
                    return new ReadMethod("readRawDateTime", "(I)Lcom/tangosol/io/pof/RawDateTime;");
                    }
                if (sClassName.equals(RawDayTimeInterval.class.getName()))
                    {
                    return new ReadMethod("readRawDayTimeInterval", "(I)Lcom/tangosol/io/pof/RawDayTimeInterval;");
                    }
                if (sClassName.equals(RawQuad.class.getName()))
                    {
                    return new ReadMethod("readRawQuad", "(I)Lcom/tangosol/io/pof/RawQuad;");
                    }
                if (sClassName.equals(RawTime.class.getName()))
                    {
                    return new ReadMethod("readRawTime", "(I)Lcom/tangosol/io/pof/RawTime;");
                    }
                if (sClassName.equals(RawTimeInterval.class.getName()))
                    {
                    return new ReadMethod("readRawTimeInterval", "(I)Lcom/tangosol/io/pof/RawTimeInterval;");
                    }
                if (sClassName.equals(RawYearMonthInterval.class.getName()))
                    {
                    return new ReadMethod("readRawYearMonthInterval", "(I)Lcom/tangosol/io/pof/RawYearMonthInterval;");
                    }
                if (sClassName.equals(BigDecimal.class.getName()))
                    {
                    return new ReadMethod("readBigDecimal", "(I)Ljava/math/BigDecimal;");
                    }
                if (sClassName.equals(BigInteger.class.getName()))
                    {
                    return new ReadMethod("readBigInteger", "(I)Ljava/math/BigInteger;");
                    }
                if (sClassName.equals(Binary.class.getName()))
                    {
                    return new ReadMethod("readBinary", "(I)Lcom/tangosol/util/Binary;");
                    }
                if (property.isCollection())
                    {
                    return new CollectionReadMethod();
                    }
                if (property.isMap())
                    {
                    return new MapReadMethod();
                    }
                return new ReadMethod("readObject", "(I)Ljava/lang/Object;");
            }
        }

    /**
     * Return {@link WriteMethod} for the specified property.
     *
     * @param property  the property to create a write method for
     * @param type      the type of the property
     *
     * @return write method for the specified property
     */
    private WriteMethod getWriteMethod(PofProperty property, Type type)
        {
        switch (type.getSort())
            {
            case Type.BOOLEAN:
                return new WriteMethod("writeBoolean", "(IZ)V");
            case Type.BYTE:
                return new WriteMethod("writeByte", "(IB)V");
            case Type.CHAR:
                return new WriteMethod("writeChar", "(IC)V");
            case Type.DOUBLE:
                return new WriteMethod("writeDouble", "(ID)V");
            case Type.FLOAT:
                return new WriteMethod("writeFloat", "(IF)V");
            case Type.INT:
                return new WriteMethod("writeInt", "(II)V");
            case Type.LONG:
                return new WriteMethod("writeLong", "(IJ)V");
            case Type.SHORT:
                return new WriteMethod("writeShort", "(IS)V");

            case Type.ARRAY:
                if ("[Z".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeBooleanArray", "(I[Z)V");
                    }
                if ("[B".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeByteArray", "(I[B)V");
                    }
                if ("[C".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeCharArray", "(I[CZ)V");
                    }
                if ("[D".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeDoubleArray", "(I[DZ)V");
                    }
                if ("[F".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeFloatArray", "(I[FZ)V");
                    }
                if ("[I".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeIntArray", "(I[IZ)V");
                    }
                if ("[J".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeLongArray", "(I[JZ)V");
                    }
                if ("[S".equals(type.getDescriptor()))
                    {
                    return new WriteMethod("writeShortArray", "(I[SZ)V");
                    }
                return getObjectArrayWriteMethod(property, type);

            default: // Type.OBJECT
                String sClassName = type.getClassName();
                if (sClassName.equals(String.class.getName()))
                    {
                    return new WriteMethod("writeString",
                                           "(ILjava/lang/String;)V");
                    }
                if (sClassName.equals(BigDecimal.class.getName()))
                    {
                    return new WriteMethod("writeBigDecimal",
                                           "(ILjava/math/BigDecimal;)V");
                    }
                if (sClassName.equals(BigInteger.class.getName()))
                    {
                    return new WriteMethod("writeBigInteger",
                                           "(ILjava/math/BigInteger;)V");
                    }
                if (sClassName.equals(Binary.class.getName()))
                    {
                    return new WriteMethod("writeBinary",
                                           "(ILcom/tangosol/util/Binary;)V");
                    }
                if (sClassName.equals(LocalDate.class.getName()))
                    {
                    return new WriteMethod("writeDate",
                                           "(ILjava/time/LocalDate;)V");
                    }
                if (sClassName.equals(LocalDateTime.class.getName()))
                    {
                    return new WriteMethod("writeDateTime",
                                           "(ILjava/time/LocalDateTime;)V");
                    }
                if (sClassName.equals(LocalTime.class.getName()))
                    {
                    return new WriteMethod("writeTime",
                                           "(ILjava/time/LocalTime;)V");
                    }
                if (sClassName.equals(OffsetDateTime.class.getName()))
                    {
                    return new WriteMethod("writeDateTimeWithZone",
                                           "(ILjava/time/OffsetDateTime;)V");
                    }
                if (sClassName.equals(OffsetTime.class.getName()))
                    {
                    return new WriteMethod("writeTimeWithZone",
                                           "(ILjava/time/OffsetTime;)V");
                    }
                if (sClassName.equals(ZonedDateTime.class.getName()))
                    {
                    return new WriteMethod("writeDateTimeWithZone",
                                           "(ILjava/time/ZonedDateTime;)V");
                    }
                if (sClassName.equals(Date.class.getName()))
                    {
                    return getDateWriteMethod(property, type);
                    }
                if (sClassName.equals("java.sql.Timestamp"))
                    {
                    return getDateWriteMethod(property, type);
                    }
                if (property.isCollection())
                    {
                    return getCollectionWriteMethod(property, type);
                    }
                if (property.isMap())
                    {
                    return getMapWriteMethod(property, type);
                    }
                if (sClassName.equals(RawDate.class.getName()))
                    {
                    return new WriteMethod("writeRawDate",
                                           "(ILcom/tangosol/io/pof/RawDate;)V");
                    }
                if (sClassName.equals(RawDateTime.class.getName()))
                    {
                    return new WriteMethod("writeRawDateTime",
                                           "(ILcom/tangosol/io/pof/RawDateTime;)V");
                    }
                if (sClassName.equals(RawDayTimeInterval.class.getName()))
                    {
                    return new WriteMethod("writeRawDayTimeInterval",
                                           "(ILcom/tangosol/io/pof/RawDayTimeInterval;)V");
                    }
                if (sClassName.equals(RawQuad.class.getName()))
                    {
                    return new WriteMethod("writeRawQuad",
                                           "(ILcom/tangosol/io/pof/RawQuad;)V");
                    }
                if (sClassName.equals(RawTime.class.getName()))
                    {
                    return new WriteMethod("writeRawTime",
                                           "(ILcom/tangosol/io/pof/RawTime;)V");
                    }
                if (sClassName.equals(RawTimeInterval.class.getName()))
                    {
                    return new WriteMethod("writeRawTimeInterval",
                                           "(ILcom/tangosol/io/pof/RawTimeInterval;)V");
                    }
                if (sClassName.equals(RawYearMonthInterval.class.getName()))
                    {
                    return new WriteMethod("writeRawYearMonthInterval",
                                           "(ILcom/tangosol/io/pof/RawYearMonthInterval;)V");
                    }
                return new WriteMethod("writeObject", "(ILjava/lang/Object;)V");
            }
        }

    /**
     * Return write method for a date/time value.
     *
     * @param property  property to create write method for
     * @param type      property type
     *
     * @return write method
     */
    private WriteMethod getDateWriteMethod(PofProperty property, Type type)
        {
        String name = "writeDateTime";
        String desc = "(I" + type.getDescriptor() + ")V";

        PofDate pd = property.asDate();
        if (pd != null)
            {
            DateMode mode = pd.getMode();
            switch (mode)
                {
                case DATE:
                    name = "writeDate";
                    break;
                case TIME:
                    name = "writeTime";
                    break;
                case DATE_TIME:
                    name = "writeDateTime";
                    break;
                }
            if (mode != DateMode.DATE)
                {
                if (pd.isIncludeTimezone())
                    {
                    name += "WithZone";
                    }
                }
            }

        return new WriteMethod(name, desc);
        }

    /**
     * Return write method for a collection.
     *
     * @param property  property to create write method for
     * @param type      property type
     *
     * @return write method
     */
    private WriteMethod getCollectionWriteMethod(PofProperty property, Type type)
        {
        Type elementClass = OBJECT_TYPE;

        PofCollection col = property.asCollection();
        if (col != null)
            {
            elementClass = type(col.getElementClass());
            }

        return new CollectionWriteMethod(elementClass);
        }

    /**
     * Return write method for a map.
     *
     * @param property  property to create write method for
     * @param type      property type
     *
     * @return write method
     */
    private WriteMethod getMapWriteMethod(PofProperty property, Type type)
        {
        Type keyClass   = OBJECT_TYPE;
        Type valueClass = OBJECT_TYPE;

        PofMap map = property.asMap();
        if (map != null)
            {
            keyClass = type(map.getKeyClass());
            if (!OBJECT_TYPE.equals(keyClass))
                {
                valueClass = type(map.getValueClass());
                }
            }

        return new MapWriteMethod(keyClass, valueClass);
        }

    /**
     * Return write method for an object array.
     *
     * @param property  property to create write method for
     * @param type      property type
     *
     * @return write method
     */
    private WriteMethod getObjectArrayWriteMethod(PofProperty property, Type type)
        {
        Type elementClass = OBJECT_TYPE;

        PofArray array = property.asArray();
        if (array != null)
            {
            elementClass = type(array.getElementClass());
            }

        return new ObjectArrayWriteMethod(elementClass);
        }

    // ---- constants -------------------------------------------------------

    /**
     * Object type constant.
     */
    private static final Type OBJECT_TYPE = Type.getType(Object.class);

    /**
     * The set of array types that support raw encoding.
     */
    private static final Set<Integer> RAW_ENCODING_TYPES =
            Set.of(Type.CHAR, Type.SHORT, Type.INT, Type.LONG, Type.FLOAT, Type.DOUBLE);

    /**
     * JsonbTransient annotation.
     */
    private static final AnnotationNode JSONB_TRANSIENT =
            new AnnotationNode("Ljakarta/json/bind/annotation/JsonbTransient;");

    // ---- data members ----------------------------------------------------

    /**
     * The {@link Schema} instance holding the types.
     */
    private Schema m_schema;

    /**
     * The {@link Logger} to use.
     */
    private Logger m_log;

    /**
     * Flag indicating whether debug output is enabled.
     */
    private boolean m_fDebug;

    /**
     * Application directories and jars used to inspect superclass constructors.
     */
    private boolean m_fSourceChecked;
    private InitializerSource m_initializerSource;
    private List<File> m_listSources = List.of();

    private final Map<String, ClassNode> m_mapMetadata = new HashMap<>();

    private final Map<String, String> m_mapDefaultDelegates = new HashMap<>();

    private List<File> m_listClassPath = Collections.emptyList();

    /**
     * A class annotated with {@link PortableType} that is being instrumented.
     */
    private ClassNode m_classNode;

    /**
     * POF type metadata for the class being instrumented.
     */
    private PofType m_type;

    /**
     * A map of POF property metadata for the class being instrumented,
     * keyed by class version when the property was first introduced, and then
     * sorted by property order/index within each version.
     */
    private TreeMap<Integer, SortedSet<PofProperty>> m_mapProperties = new TreeMap<>();

    /**
     * A map of all the fields of the class being instrumented, keyed by field name.
     */
    private Map<String, FieldNode> m_mapFields;
    }
