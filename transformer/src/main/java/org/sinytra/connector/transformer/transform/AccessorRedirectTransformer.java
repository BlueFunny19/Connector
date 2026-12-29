package org.sinytra.connector.transformer.transform;

import static org.sinytra.adapter.util.AdapterUtil.getAnnotation;
import static org.sinytra.adapter.util.AdapterUtil.getAnnotationValue;

import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Shadow;

import org.sinytra.adapter.api.PatchResult;
import org.sinytra.adapter.api.RefmapHolder;
import org.sinytra.adapter.model.constant.MixinAnnotations;
import org.sinytra.adapter.util.MixinBridge;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;

public final class AccessorRedirectTransformer implements ClassNodeTransformer.ClassProcessor {
    private final RefmapHolder refmap;

    public AccessorRedirectTransformer(RefmapHolder refmap) {
        this.refmap = refmap;
    }

    @Override
    public PatchResult process(ClassNode node) {
        AnnotationNode mixin = getAnnotation(node.invisibleAnnotations, MixinAnnotations.MIXIN);
        if (mixin == null) {
            return PatchResult.PASS;
        }

        String target = findTarget(node, mixin);
        Map<String, String> replacements = target == null ? null : FieldToMethodTransformer.REPLACEMENTS.get(target);
        if (replacements == null) {
            return PatchResult.PASS;
        }

        boolean changed = false;
        for (MethodNode method : node.methods) {
            AnnotationNode accessor = getAnnotation(method.visibleAnnotations, MixinAnnotations.ACCESSOR);
            if (accessor == null || (method.access & Opcodes.ACC_STATIC) != 0 || !method.desc.startsWith("()")) {
                continue;
            }

            String field = getAnnotationValue(accessor, "value");
            if (field == null || field.isEmpty()) {
                field = MixinBridge.getAccessorFieldName(method.name);
            }
            if (field == null) {
                continue;
            }

            String mapped = this.refmap.remap(node.name, field);
            int descriptor = mapped.indexOf(':');
            String name = descriptor < 0 ? mapped : mapped.substring(0, descriptor);
            String getter = replacements.get(name.substring(name.lastIndexOf(';') + 1));
            if (getter != null) {
                redirect(method, accessor, getter);
                changed = true;
            }
        }
        return changed ? PatchResult.APPLY : PatchResult.PASS;
    }

    @Nullable
    private String findTarget(ClassNode node, AnnotationNode mixin) {
        List<Type> types = getAnnotationValue(mixin, "value");
        List<String> names = getAnnotationValue(mixin, "targets");
        if (types != null && types.size() == 1 && (names == null || names.isEmpty())) {
            return types.getFirst().getInternalName();
        }
        if (names != null && names.size() == 1 && (types == null || types.isEmpty())) {
            return this.refmap.remap(node.name, names.getFirst()).replace('.', '/');
        }
        return null;
    }

    private static void redirect(MethodNode method, AnnotationNode accessor, String getter) {
        method.visibleAnnotations.remove(accessor);
        if (method.name.equals(getter)) {
            // A generated invoker here would overwrite its own target and recurse. The target already
            // implements this signature. A synthetic shadow keeps the interface loadable as an accessor.
            method.access |= Opcodes.ACC_SYNTHETIC;
            method.visitAnnotation(Type.getDescriptor(Shadow.class), true).visitEnd();
        } else {
            // Preserve the accessor name so callers in other classes and jars need no renaming.
            var invoker = method.visitAnnotation(MixinAnnotations.INVOKER, true);
            invoker.visit("value", getter);
            invoker.visit("remap", false);
            invoker.visitEnd();
        }
    }
}
