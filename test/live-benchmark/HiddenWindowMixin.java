package com.haikalat.check.performance.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.function.IntSupplier;

import static org.lwjgl.glfw.GLFW.*;

/** The isolated launcher disables the early window, so these hints apply to window creation. */
@Mixin(Window.class)
abstract class HiddenWindowMixin {
    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target =
            "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"),
            index = 0)
    private IntSupplier hostperf$hideBeforeCreate(IntSupplier width) {
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
        if (Boolean.getBoolean("hostperf.noErrorContext")) glfwWindowHint(GLFW_CONTEXT_NO_ERROR, GLFW_TRUE);
        return width;
    }
}
