package org.sinytra.connector.mod.mixin.recipebook;

import java.util.List;
import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.RecipeBookCategories;

@Mixin(RecipeBookCategories.class)
public interface RecipeBookCategoriesAccessor {
    @Accessor("AGGREGATE_CATEGORIES")
    @Mutable
    static void setAGGREGATE_CATEGORIES(Map<RecipeBookCategories, List<RecipeBookCategories>> map) {
        throw new UnsupportedOperationException();
    }
}
