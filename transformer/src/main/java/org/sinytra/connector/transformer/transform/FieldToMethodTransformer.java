package org.sinytra.connector.transformer.transform;

import java.util.Map;
import java.util.Objects;

import com.google.common.collect.ImmutableMap;
import com.mojang.logging.LogUtils;
import net.fabricmc.classtweaker.api.ClassTweaker;
import net.fabricmc.classtweaker.api.ClassTweakerReader;
import net.fabricmc.classtweaker.api.ClassTweakerWriter;
import net.fabricmc.classtweaker.api.visitor.AccessWidenerVisitor;
import net.fabricmc.classtweaker.api.visitor.ClassTweakerVisitor;
import net.fabricmc.classtweaker.visitors.ForwardingVisitor;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;

import net.neoforged.art.api.Transformer;
import net.neoforged.srgutils.IMappingFile;

import org.sinytra.adapter.api.PatchResult;
import org.sinytra.connector.transformer.patch.ClassNodeTransformer;

public final class FieldToMethodTransformer implements ClassNodeTransformer.ClassProcessor {
    public static final Map<String, Map<String, String>> REPLACEMENTS = ImmutableMap
            .<String, Map<String, String>>builder()
            // These fields have dynamic getters on NeoForge.
            .put("net.minecraft.world.level.biome.Biome", Map.of(
                    "climateSettings", "getModifiedClimateSettings",
                    "specialEffects", "getModifiedSpecialEffects"))
            .put("net.minecraft.world.level.levelgen.structure.Structure", Map.of(
                    "settings", "getModifiedStructureSettings"))
            .put("net.minecraft.world.level.block.FlowerPotBlock", Map.of(
                    "potted", "getPotted"))
            .buildOrThrow();

    private static final Logger LOGGER = LogUtils.getLogger();
    private final String accessWidenerResource;
    private final Map<String, Map<String, String>> mappedReplacements;

    public FieldToMethodTransformer(String accessWidenerResource, IMappingFile mappings) {
        this.accessWidenerResource = accessWidenerResource;
        var classes = ImmutableMap.<String, Map<String, String>>builder();
        REPLACEMENTS.forEach((cls, replacements) -> {
            var classMap = Objects.requireNonNull(mappings.getClass(cls.replace('.', '/')));
            var fields = ImmutableMap.<String, String>builder();
            replacements.forEach((field, getter) -> fields.put(classMap.remapField(field), getter));
            classes.put(classMap.getMapped(), fields.buildOrThrow());
        });
        this.mappedReplacements = classes.buildOrThrow();
    }

    @Override
    public PatchResult process(ClassNode node) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (!(instruction instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD) {
                    continue;
                }

                var fields = this.mappedReplacements.get(field.owner);
                String getter = fields == null ? null : fields.get(field.name);
                if (getter != null) {
                    LOGGER.trace("Redirecting {}.{} to {} in {}#{}", field.owner, field.name, getter,
                            node.name, method.name);
                    method.instructions.set(field, new MethodInsnNode(Opcodes.INVOKEVIRTUAL, field.owner,
                            getter, "()" + field.desc, false));
                    changed = true;
                }
            }
        }
        return changed ? PatchResult.APPLY : PatchResult.PASS;
    }

    @Override
    public Transformer.ResourceEntry process(Transformer.ResourceEntry entry) {
        if (entry.getName().equals(this.accessWidenerResource)) {
            ClassTweakerWriter writer = ClassTweakerWriter.create(ClassTweaker.CT_LATEST);

            ClassTweakerVisitor visitor = new FilteringClassTweakerVisitor(writer);
            ClassTweakerReader.create(visitor).read(entry.getData());

            return Transformer.ResourceEntry.create(entry.getName(), entry.getTime(), writer.getOutput());
        }
        return entry;
    }

    private final class FilteringClassTweakerVisitor extends ForwardingVisitor {
        FilteringClassTweakerVisitor(ClassTweakerVisitor writer) {
            super(writer);
        }

        @Override
        @Nullable
        public AccessWidenerVisitor visitAccessWidener(String owner) {
            var parent = super.visitAccessWidener(owner);
            var fields = mappedReplacements.get(owner);
            if (fields == null || parent == null) {
                return parent;
            }

            return new AccessWidenerVisitor() {
                @Override
                public void visitClass(AccessType access, boolean transitive) {
                    parent.visitClass(access, transitive);
                }

                @Override
                public void visitMethod(String name, String descriptor, AccessType access, boolean transitive) {
                    parent.visitMethod(name, descriptor, access, transitive);
                }

                @Override
                public void visitField(String name, String descriptor, AccessType access, boolean transitive) {
                    if (!fields.containsKey(name)) {
                        parent.visitField(name, descriptor, access, transitive);
                    }
                }
            };
        }
    }
}
