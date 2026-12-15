#!/usr/bin/env python3
from pathlib import Path
import sys

project = Path(sys.argv[1])
entity = project / "src/main/java/net/rerminator/manhunt/entity/TerminatorEntity.java"
brain = project / "src/main/java/net/rerminator/manhunt/ai/TerminatorBrain.java"

e = entity.read_text()
old_import = "import net.minecraft.world.food.FoodProperties;\n"
if old_import in e:
    e = e.replace(old_import, "")
old_eat = """    @Override public ItemStack eat(Level level, ItemStack food) {
        FoodProperties fp = food.getFoodProperties(this);
        ItemStack r = super.eat(level, food);
        if (fp != null && !level.isClientSide) heal(fp.nutrition());
        return r;
    }
"""
new_eat = """    /** The two-argument LivingEntity.eat method is final; customize its supported three-argument hook. */
    @Override public ItemStack eat(Level level, ItemStack food, net.minecraft.world.food.FoodProperties properties) {
        ItemStack result = super.eat(level, food, properties);
        if (!level.isClientSide) heal(properties.nutrition());
        return result;
    }
"""
if old_eat not in e:
    raise SystemExit("Expected old eat override was not found; refusing an unsafe partial patch.")
e = e.replace(old_eat, new_eat, 1)
entity.write_text(e)

b = brain.read_text()
b = b.replace("import net.neoforged.neoforge.common.CommonHooks;\n", "")
old_call = "CommonHooks.getBurnTime(s, RecipeType.SMELTING)"
if b.count(old_call) != 3:
    raise SystemExit(f"Expected 3 obsolete fuel calls, found {b.count(old_call)}; refusing an unsafe partial patch.")
b = b.replace(old_call, "s.getBurnTime(RecipeType.SMELTING)")
brain.write_text(b)

print("Applied TerminatorEntity eat-hook and ItemStack fuel API fixes.")
