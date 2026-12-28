package org.sinytra.connector.transformer.transform;

import static org.objectweb.asm.Opcodes.ACC_ABSTRACT;
import static org.objectweb.asm.Opcodes.ACC_PRIVATE;
import static org.objectweb.asm.Opcodes.ACC_STATIC;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.gen.AccessorInfo;

import net.neoforged.art.api.ClassProvider;
import net.neoforged.art.api.Transformer;
import net.neoforged.art.internal.EnhancedRemapper;
import net.neoforged.srgutils.IMappingFile;

import org.sinytra.adapter.analysis.flow.DataFlow;
import org.sinytra.adapter.model.ann.AnnotationHandle;
import org.sinytra.adapter.model.ann.AnnotationValueHandle;
import org.sinytra.adapter.model.constant.MixinAnnotations;
import org.sinytra.connector.transformer.jar.IntermediateMapping;

public final class OptimizedRenamingTransformer implements Transformer {
    private static final Pattern CLASS_DESC_PATTERN = Pattern.compile("^L[a-zA-Z0-9/$_]+;$");
    private static final Pattern FQN_CLASS_NAME_PATTERN = Pattern.compile("^(?:[a-zA-Z0-9$_]+\\.)*[a-zA-Z0-9$_]+$");
    private static final Pattern INTERNAL_CLASS_NAME_PATTERN = Pattern.compile("^(?:[a-zA-Z0-9$_]+/)*[a-zA-Z0-9$_]+$");
    private static final String OPTIONAL_OWNER = "(?<owner>L[a-zA-Z0-9/_$]+;)?";
    private static final String FIELD_TYPE = "\\[*(?:[ZCBSIFJD]|L[a-zA-Z0-9/_$]+;)";
    private static final Pattern FIELD_QUALIFIER_PATTERN = Pattern.compile(
            OPTIONAL_OWNER + "(?<name>\\w+)(?::(?<desc>" + FIELD_TYPE + "))?");
    private static final Pattern METHOD_QUALIFIER_PATTERN = Pattern.compile(
            OPTIONAL_OWNER + "(?<name>[\\w$<>]*)(?<desc>\\((?:" + FIELD_TYPE + ")*\\)(?:V|" + FIELD_TYPE + "))");
    private static final String ACCESSOR_METHOD_PATTERN = "^.*(Method_|Field_|Comp_).*$";
    private static final Pattern REGEX_DESC_PATTERN = Pattern.compile("^.*(net\\\\/minecraft\\\\/class_\\d{4}).*$");

    private final MixinAwareEnhancedRemapper remapper;
    private final boolean remapRefs;

    public OptimizedRenamingTransformer(MixinAwareEnhancedRemapper remapper, boolean remapRefs) {
        this.remapper = remapper;
        this.remapRefs = remapRefs;
    }

    @Override
    public ClassEntry process(ClassEntry entry) {
        var reader = new ClassReader(entry.getData());
        var node = new ClassNode();
        reader.accept(new SourceCallVisitor(reader, node), 0);
        postProcess(node, reader.getClassName());

        var writer = new ClassWriter(0);
        node.accept(writer);
        byte[] data = writer.toByteArray();
        if (entry.isMultiRelease()) {
            return ClassEntry.create(node.name, entry.getTime(), data, entry.getVersion());
        }
        return ClassEntry.create(node.name + ".class", entry.getTime(), data);
    }

    private void postProcess(ClassNode node, String sourceOwner) {
        // Mixin annotations decide whether their string references are already remapped.
        // Wait until we have read the full annotation before rewriting those values.
        PostProcessRemapper postProcessRemapper = new PostProcessRemapper(this.remapper.flatMappings, this.remapper);
        if (node.visibleAnnotations != null) {
            for (AnnotationNode annotation : node.visibleAnnotations) {
                postProcessRemapper.mapAnnotationValues(annotation.values);
            }
        }
        if (node.invisibleAnnotations != null) {
            for (AnnotationNode annotation : node.invisibleAnnotations) {
                postProcessRemapper.mapAnnotationValues(annotation.values);
            }
        }
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations != null) {
                for (AnnotationNode annotation : method.visibleAnnotations) {
                    processMixinAnnotation(annotation, postProcessRemapper);
                }
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode ldc) {
                    ldc.cst = postProcessRemapper.mapValue(ldc.cst);
                }
                if (insn instanceof InvokeDynamicInsnNode indy) {
                    indy.bsm = (Handle) postProcessRemapper.mapValue(indy.bsm);
                    for (int i = 0; i < indy.bsmArgs.length; i++) {
                        indy.bsmArgs[i] = postProcessRemapper.mapValue(indy.bsmArgs[i]);
                    }
                }
            }
            disableDuplicateOverrides(sourceOwner, node, method);
        }
        for (FieldNode field : node.fields) {
            field.value = postProcessRemapper.mapValue(field.value);
        }
    }

    // Two different virtual methods can collapse to one name. Distinguish a real recursive call
    // from a call to the other inherited method while both source and mapped names are available.
    private final class SourceCallVisitor extends ClassVisitor {
        private final ClassReader source;
        private final ClassNode target;

        SourceCallVisitor(ClassReader source, ClassNode target) {
            super(Opcodes.ASM9, remapper.createClassRemapper(target));
            this.source = source;
            this.target = target;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            var delegate = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ((access & (ACC_STATIC | ACC_PRIVATE | ACC_ABSTRACT)) != 0 || source.getSuperName() == null) {
                return delegate;
            }
            var method = target.methods.getLast();
            return new MethodVisitor(Opcodes.ASM9, delegate) {
                private List<MethodInsnNode> collisions;

                @Override
                public void visitMethodInsn(int opcode, String owner, String call, String desc, boolean itf) {
                    super.visitMethodInsn(opcode, owner, call, desc, itf);
                    if (opcode != Opcodes.INVOKEVIRTUAL || !owner.equals(source.getClassName())
                            || call.equals(name) && desc.equals(descriptor)) {
                        return;
                    }
                    if (method.instructions.getLast() instanceof MethodInsnNode mapped
                            && mapped.name.equals(method.name) && mapped.desc.equals(method.desc)
                            && remapper.findSourceMethods(source.getSuperName(), mapped.name, mapped.desc)
                                    .anyMatch(parent -> parent.getName().equals(call)
                                            && parent.getDescriptor().equals(desc)
                                            && (parent.getAccess() & (ACC_PRIVATE | ACC_STATIC | ACC_ABSTRACT)) == 0)) {
                        if (this.collisions == null) {
                            this.collisions = new ArrayList<>();
                        }
                        this.collisions.add(mapped);
                    }
                }

                @Override
                public void visitEnd() {
                    super.visitEnd();
                    if (this.collisions != null) {
                        var flow = DataFlow.of(method);
                        for (var call : this.collisions) {
                            var operands = flow.resolveCallOperandProducers(call);
                            if (operands != null && !operands.isEmpty()
                                    && operands.getFirst() instanceof VarInsnNode receiver
                                    && receiver.getOpcode() == Opcodes.ALOAD && receiver.var == 0) {
                                call.setOpcode(Opcodes.INVOKESPECIAL);
                                call.owner = target.superName;
                            }
                        }
                    }
                }
            };
        }
    }

    private void disableDuplicateOverrides(String sourceOwner, ClassNode node, MethodNode method) {
        if (node.superName == null || remapper.findSourceMethods(sourceOwner, method.name, method.desc)
                .noneMatch(source -> !source.getName().equals(method.name)
                        && (source.getAccess() & (ACC_PRIVATE | ACC_STATIC)) == 0)) {
            return;
        }
        int index = 1;
        for (MethodNode other : node.methods) {
            if (other != method && other.name.equals(method.name) && other.desc.equals(method.desc)) {
                other.name += "$connector_disabled$" + index++;
            }
        }
    }

    private void processMixinAnnotation(AnnotationNode annotation, PostProcessRemapper postProcessRemapper) {
        AnnotationHandle handle = new AnnotationHandle(annotation);
        // Take care of regex method specifiers
        handle.<List<String>>getValue("method")
                .map(AnnotationValueHandle::get)
                .filter(list -> list.size() == 1 && list.getFirst().startsWith("desc="))
                .ifPresent(h -> {
                    String method = h.getFirst();
                    Matcher matcher = REGEX_DESC_PATTERN.matcher(method);
                    if (matcher.matches()) {
                        String className = matcher.group(1);
                        String mapped = this.remapper.flatMappings.map(className.replace("\\/", "/"));
                        if (mapped != null) {
                            String mappedClassName = mapped.replace("/", "\\/");
                            String mappedMethod = method.replace(className, mappedClassName);
                            h.set(0, mappedMethod);
                        }
                    }
                });
        // If remap has been set to false during compilation, we must manually map the annotation values ourselves
        // instead of relying on the provided refmap
        if (this.remapRefs || handle.<Boolean>getValue("remap").map(h -> !h.get()).orElse(false)) {
            postProcessRemapper.mapAnnotationValues(annotation.values);
        }
    }

    private record PostProcessRemapper(IntermediateMapping flatMappings, Remapper remapper) {
        public void mapAnnotationValues(List values) {
            if (values != null) {
                for (int i = 1; i < values.size(); i += 2) {
                    values.set(i, mapAnnotationValue(values.get(i)));
                }
            }
        }

        public Object mapAnnotationValue(Object obj) {
            if (obj instanceof AnnotationNode annotation) {
                mapAnnotationValues(annotation.values);
            } else if (obj instanceof List list) {
                list.replaceAll(this::mapAnnotationValue);
            } else {
                return mapValue(obj);
            }
            return obj;
        }

        public Object mapValue(Object value) {
            if (value instanceof String str) {
                if (CLASS_DESC_PATTERN.matcher(str).matches()) {
                    String mapped = this.flatMappings.map(str.substring(1, str.length() - 1));
                    if (mapped != null) {
                        return 'L' + mapped + ';';
                    }
                } else if (FQN_CLASS_NAME_PATTERN.matcher(str).matches()) {
                    String mapped = this.flatMappings.map(str.replace('.', '/'));
                    if (mapped != null) {
                        return mapped.replace('/', '.');
                    }
                } else if (INTERNAL_CLASS_NAME_PATTERN.matcher(str).matches()) {
                    String mapped = this.flatMappings.map(str);
                    if (mapped != null) {
                        return mapped;
                    }
                }

                // LDC constants also contain resource IDs like "minecraft:full". Mixin's selector parser
                // treats the part after the colon as a field descriptor and rejects ordinary IDs.
                if (str.indexOf('(') >= 0) {
                    Matcher method = METHOD_QUALIFIER_PATTERN.matcher(str);
                    if (method.matches()) {
                        String owner = method.group("owner");
                        String desc = method.group("desc");
                        String mappedOwner = owner == null ? "" : this.remapper.mapDesc(owner);
                        String mappedName = this.flatMappings.mapMethodOrDefault(method.group("name"), desc);

                        return mappedOwner + mappedName + this.remapper.mapMethodDesc(desc);
                    }
                } else {
                    Matcher field = FIELD_QUALIFIER_PATTERN.matcher(str);
                    if (field.matches()) {
                        String owner = field.group("owner");
                        String name = field.group("name");
                        String desc = field.group("desc");

                        if (owner != null || name.startsWith("field_") || name.startsWith("comp_")) {
                            String mappedOwner = owner == null ? "" : this.remapper.mapDesc(owner);
                            String mappedName = Objects.requireNonNullElse(this.flatMappings.mapField(name, desc),
                                    name);
                            String mappedType = desc == null ? "" : ":" + this.remapper.mapDesc(desc);

                            return mappedOwner + mappedName + mappedType;
                        }
                    }
                }

                String mapped = this.flatMappings.map(str);
                if (mapped != null) {
                    return mapped;
                }
            }
            return this.remapper.mapValue(value);
        }
    }

    public static final class IntermediaryClassProvider implements ClassProvider {
        private final ClassProvider upstream;
        private final IMappingFile forwardMapping;
        private final EnhancedRemapper remapper;

        private final Map<String, Optional<IClassInfo>> classCache = new ConcurrentHashMap<>();

        public IntermediaryClassProvider(ClassProvider upstream, IMappingFile forwardMapping,
                IMappingFile reverseMapping, Consumer<String> log) {
            this.upstream = upstream;
            this.forwardMapping = forwardMapping;
            this.remapper = new EnhancedRemapper(upstream, reverseMapping, log);
        }

        @Override
        public Optional<? extends IClassInfo> getClass(String s) {
            return this.classCache.computeIfAbsent(s, this::computeClassInfo)
                    .or(() -> this.upstream.getClass(s));
        }

        @Override
        public Optional<byte[]> getClassBytes(String cls) {
            return this.upstream.getClassBytes(this.forwardMapping.remapClass(cls));
        }

        private Optional<IClassInfo> computeClassInfo(String cls) {
            return getClassBytes(cls).map(data -> {
                ClassReader reader = new ClassReader(data);
                ClassNode header = new ClassNode();
                ClassVisitor visitor = this.remapper.createClassRemapper(header);
                MixinTargetAnalyzer analyzer = new MixinTargetAnalyzer(Opcodes.ASM9, visitor);
                reader.accept(analyzer, ClassReader.SKIP_CODE);
                analyzer.targets.remove(cls);

                IClassInfo info = IClassInfo.fromClassNode(header);
                return !analyzer.targets.isEmpty() ? new MixinClassInfo(info, analyzer.targets) : info;
            });
        }

        @Override
        public void close() throws IOException {
            this.upstream.close();
        }
    }

    public static class MixinAwareEnhancedRemapper extends EnhancedRemapper {
        private final IntermediateMapping flatMappings;

        public MixinAwareEnhancedRemapper(ClassProvider classProvider, IMappingFile map,
                IntermediateMapping flatMappings, Consumer<String> log) {
            super(classProvider, map, log);
            this.flatMappings = flatMappings;
        }

        @Override
        public String map(final String key) {
            String fastMapped = this.flatMappings.map(key);
            if (fastMapped != null) {
                return fastMapped;
            }
            return super.map(key);
        }

        @Override
        public String mapFieldName(String owner, String name, String descriptor) {
            String fastMapped = this.flatMappings.mapField(name, descriptor);
            if (fastMapped != null) {
                return fastMapped;
            }
            return getClassProvider().getClass(owner)
                    .map(cls -> {
                        if (cls instanceof MixinClassInfo mcls) {
                            for (String parent : mcls.computedParents()) {
                                String mapped = super.mapFieldName(parent, name, descriptor);
                                if (!name.equals(mapped)) {
                                    return mapped;
                                }
                            }
                        }
                        return null;
                    })
                    .orElseGet(() -> super.mapFieldName(owner, name, descriptor));
        }

        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            String fastMapped = this.flatMappings.mapMethod(name, descriptor);
            if (fastMapped != null) {
                return fastMapped;
            }
            return getClassProvider().getClass(owner)
                    .map(cls -> {
                        // Handle methods belonging to interfaces added through @Implements
                        if (cls instanceof MixinClassInfo && !name.startsWith("lambda$")) {
                            int interfacePrefix = name.indexOf("$");
                            if (interfacePrefix > -1 && name.lastIndexOf("$") == interfacePrefix) {
                                String actualName = name.substring(interfacePrefix + 1);
                                String fastMappedLambda = this.flatMappings.mapMethod(actualName, descriptor);
                                String mapped = fastMappedLambda != null
                                        ? fastMappedLambda
                                        : mapMethodName(owner, actualName, descriptor);
                                return name.substring(0, interfacePrefix + 1) + mapped;
                            }
                            if (name.matches(ACCESSOR_METHOD_PATTERN)) {
                                AccessorInfo.AccessorName accessorName = AccessorInfo.AccessorName.of(name);
                                if (accessorName != null) {
                                    String mapped = this.flatMappings.mapMethod(accessorName.name, descriptor);
                                    if (mapped != null) {
                                        return accessorName.prefix + mapped.substring(0, 1).toUpperCase()
                                                + mapped.substring(1);
                                    }
                                }
                            }
                        }
                        return null;
                    })
                    .orElseGet(() -> super.mapMethodName(owner, name, descriptor));
        }

        @Override
        public String mapPackageName(String name) {
            // We don't need to map these
            return name;
        }
    }

    private static class MixinTargetAnalyzer extends ClassVisitor {
        private final Set<String> targets = new HashSet<>();

        public MixinTargetAnalyzer(int api, ClassVisitor classVisitor) {
            super(api, classVisitor);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            AnnotationVisitor visitor = super.visitAnnotation(descriptor, visible);
            return MixinAnnotations.MIXIN.equals(descriptor)
                    ? new MixinAnnotationVisitor(this.api, visitor, this.targets, null)
                    : visitor;
        }
    }

    private static class MixinAnnotationVisitor extends AnnotationVisitor {
        private final Set<String> targets;
        private final String attributeName;

        public MixinAnnotationVisitor(int api, AnnotationVisitor annotationVisitor, Set<String> targets,
                String attributeName) {
            super(api, annotationVisitor);

            this.targets = targets;
            this.attributeName = attributeName;
        }

        @Override
        public void visit(String name, Object value) {
            super.visit(name, value);
            if ("value".equals(this.attributeName) && value instanceof Type type) {
                this.targets.add(type.getInternalName());
            }
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            return new MixinAnnotationVisitor(this.api, super.visitArray(name), this.targets, name);
        }
    }

    private record MixinClassInfo(ClassProvider.IClassInfo wrapped,
            Set<String> computedParents) implements ClassProvider.IClassInfo {
        // Hacky way to "inject" members from the computed parent while preserving the real ones
        @Override
        public Collection<String> getInterfaces() {
            return Stream.concat(this.wrapped.getInterfaces().stream(), this.computedParents.stream()).toList();
        }

        @Override
        public int getAccess() {
            return this.wrapped.getAccess();
        }

        @Override
        public String getName() {
            return this.wrapped.getName();
        }

        @Override
        public @Nullable String getSuper() {
            return this.wrapped.getSuper();
        }

        @Override
        public Collection<? extends ClassProvider.IFieldInfo> getFields() {
            return this.wrapped.getFields();
        }

        @Override
        public Optional<? extends ClassProvider.IFieldInfo> getField(String name) {
            return this.wrapped.getField(name);
        }

        @Override
        public Collection<? extends ClassProvider.IMethodInfo> getMethods() {
            return this.wrapped.getMethods();
        }

        @Override
        public Optional<? extends ClassProvider.IMethodInfo> getMethod(String name, String desc) {
            return this.wrapped.getMethod(name, desc);
        }
    }
}
