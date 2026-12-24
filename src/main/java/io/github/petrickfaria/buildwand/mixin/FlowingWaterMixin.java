package io.github.petrickfaria.buildwand.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.petrickfaria.buildwand.WandWater;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FlowingFluid.class)
abstract class FlowingWaterMixin {
    @WrapMethod(method = "tick")
    private void buildwand$trackSpread(ServerLevel level, BlockPos pos, BlockState block, FluidState fluid,
                                      Operation<Void> original) {
        if (!fluid.is(FluidTags.WATER)) {
            original.call(level, pos, block, fluid);
            return;
        }
        if (WandWater.delay(level, pos, fluid)) return;
        try (var flow = WandWater.flow(level, pos)) {
            original.call(level, pos, block, fluid);
        }
    }

    @Inject(method = "getNewLiquid", at = @At("HEAD"))
    private void buildwand$startSources(ServerLevel level, BlockPos pos, BlockState block,
                                       CallbackInfoReturnable<FluidState> callback) {
        WandWater.startSources(level);
    }

    @WrapOperation(method = "getNewLiquid", at = @At(value = "INVOKE",
        target = "Lnet/neoforged/neoforge/event/EventHooks;canCreateFluidSource(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean buildwand$source(ServerLevel level, BlockPos pos, BlockState block,
                                     Operation<Boolean> original) {
        return original.call(level, pos, block) && WandWater.source(level, pos);
    }

    @Inject(method = "getNewLiquid", at = @At("RETURN"))
    private void buildwand$renewal(ServerLevel level, BlockPos pos, BlockState block,
                                   CallbackInfoReturnable<FluidState> callback) {
        WandWater.renewal(level, pos, callback.getReturnValue());
    }
}
