package org.sinytra.connector.mod.mixin.recipebook;

import static net.minecraft.client.RecipeBookCategories.BLAST_FURNACE_BLOCKS;
import static net.minecraft.client.RecipeBookCategories.BLAST_FURNACE_MISC;
import static net.minecraft.client.RecipeBookCategories.BLAST_FURNACE_SEARCH;
import static net.minecraft.client.RecipeBookCategories.CRAFTING_BUILDING_BLOCKS;
import static net.minecraft.client.RecipeBookCategories.CRAFTING_EQUIPMENT;
import static net.minecraft.client.RecipeBookCategories.CRAFTING_MISC;
import static net.minecraft.client.RecipeBookCategories.CRAFTING_REDSTONE;
import static net.minecraft.client.RecipeBookCategories.CRAFTING_SEARCH;
import static net.minecraft.client.RecipeBookCategories.FURNACE_BLOCKS;
import static net.minecraft.client.RecipeBookCategories.FURNACE_FOOD;
import static net.minecraft.client.RecipeBookCategories.FURNACE_MISC;
import static net.minecraft.client.RecipeBookCategories.FURNACE_SEARCH;
import static net.minecraft.client.RecipeBookCategories.SMOKER_FOOD;
import static net.minecraft.client.RecipeBookCategories.SMOKER_SEARCH;

import java.util.List;
import java.util.Map;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.client.RecipeBookCategories;

@Mixin(RecipeBookCategories.class)
public abstract class RecipeBookCategoriesMixin {
    @Redirect(
            method = "<clinit>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/neoforged/neoforge/client/RecipeBookManager;getAggregateCategories()Ljava/util/Map;"),
            remap = false)
    private static Map<RecipeBookCategories, List<RecipeBookCategories>> getAggregateCategories() {
        // Start with vanilla categories. RecipeBookManager.init() merges the modded categories later.
        return ImmutableMap.of(
                CRAFTING_SEARCH,
                ImmutableList.of(CRAFTING_EQUIPMENT, CRAFTING_BUILDING_BLOCKS, CRAFTING_MISC, CRAFTING_REDSTONE),
                FURNACE_SEARCH, ImmutableList.of(FURNACE_FOOD, FURNACE_BLOCKS, FURNACE_MISC),
                BLAST_FURNACE_SEARCH, ImmutableList.of(BLAST_FURNACE_BLOCKS, BLAST_FURNACE_MISC),
                SMOKER_SEARCH, ImmutableList.of(SMOKER_FOOD));
    }
}
