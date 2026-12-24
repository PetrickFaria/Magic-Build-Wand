package io.github.petrickfaria.buildwand.mixin;

import io.github.petrickfaria.buildwand.WandWater;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Level.class)
abstract class WaterChangeMixin {
    @Inject(method = "markAndNotifyBlock", at = @At("HEAD"), remap = false)
    private void buildwand$recordWater(BlockPos pos, LevelChunk chunk, BlockState before, BlockState after,
                                       int flags, int updates, CallbackInfo callback) {
        if ((Object) this instanceof ServerLevel level) {
            WandWater.blockChanged(level, pos, before);
        }
    }
}
