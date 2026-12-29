package org.sinytra.connector.transformer.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodInsnNode;

import org.sinytra.adapter.api.BytecodeFixerUpper;
import org.sinytra.adapter.api.ClassLookup;
import org.sinytra.adapter.api.SimpleTypeAdapter;
import org.sinytra.adapter.api.TypeAdapter;
import org.sinytra.connector.transformer.TransformerEnvironment;
import org.sinytra.connector.transformer.transform.TransformerUtil;

public class BytecodeFixerUpperFrontend {
    private static final List<TypeAdapter> FIELD_TYPE_ADAPTERS = List.of(
            new SimpleTypeAdapter(Type.getObjectType("net/minecraft/core/Holder$Reference"),
                    Type.getObjectType("java/lang/Object"),
                    (list, insn) -> list.insert(insn,
                            new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/core/Holder$Reference", "value",
                                    "()Ljava/lang/Object;"))),
            new SimpleTypeAdapter(Type.getObjectType("net/minecraft/resources/Identifier"),
                    Type.getObjectType("java/lang/String"),
                    (list, insn) -> list.insert(insn,
                            new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/resources/Identifier", "toString",
                                    "()Ljava/lang/String;"))),
            new SimpleTypeAdapter(Type.getObjectType("net/minecraft/world/item/ItemStack"),
                    Type.getObjectType("net/minecraft/world/item/Item"),
                    (list, insn) -> list.insert(insn,
                            new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/world/item/ItemStack", "getItem",
                                    "()Lnet/minecraft/world/item/Item;"))),
            new SimpleTypeAdapter(Type.getObjectType("net/minecraft/world/entity/Mob"),
                    Type.getObjectType("net/minecraft/world/entity/monster/Monster"), (list, insn) -> {
                    }));

    private final BytecodeFixerUpper bfu;
    private final Path generatedJarPath;

    public BytecodeFixerUpperFrontend(ClassLookup cleanLookup, ClassLookup dirtyLookup,
            TransformerEnvironment environment) {
        this.bfu = new BytecodeFixerUpper(cleanLookup, dirtyLookup, FIELD_TYPE_ADAPTERS);

        this.generatedJarPath = environment.getGeneratedJarPath();
    }

    public BytecodeFixerUpper unwrap() {
        return this.bfu;
    }

    public void saveGeneratedAdapterJar() throws IOException {
        Path directory = Files.createDirectories(this.generatedJarPath.getParent());
        Path temporary = Files.createTempFile(directory, "adapter-", ".jar");
        try {
            Attributes attributes = new Attributes();
            attributes.putValue("FMLModType", "GAMELIBRARY");
            if (this.bfu.getGenerator().save(temporary, attributes)) {
                TransformerUtil.replace(temporary, this.generatedJarPath);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
