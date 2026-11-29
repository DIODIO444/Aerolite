package net.ccbluex.liquidbounce.utils.render

import net.ccbluex.liquidbounce.utils.MinecraftInstance
import net.ccbluex.liquidbounce.utils.client.ClientUtils
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.client.renderer.Tessellator
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.client.shader.Framebuffer
import net.minecraft.client.shader.ShaderGroup
import net.minecraft.util.ResourceLocation
import org.lwjgl.opengl.GL11
import kotlin.math.ceil

/**
 * Area blur (two directional blurArea passes).
 *
 * Performance notes:
 *  - Only one ShaderGroup is created (lazily) and shared by every caller; the old implementation
 *    compiled the same "shaders/post/blurArea.json" pipeline twice and kept two full-resolution
 *    framebuffer sets alive, plus a third unused Framebuffer.
 *  - [blur] clips the two full screen passes with GL_SCISSOR_TEST to the blurred rectangle (plus
 *    the kernel radius). The passes only ever write inside that rectangle, so the generated image
 *    is identical while fragments outside of it are never shaded. A small HUD region now costs a
 *    fraction of a full screen blur instead of two full screen passes.
 *  - [draw], the old HUD/ClickGui entry point, never composited its result and is now a no-op.
 */
object BlurUtils : MinecraftInstance() {

    private var shaderGroup: ShaderGroup? = null
    private var resultBuffer: Framebuffer? = null

    private var buffersCreated = false
    private var lastFactor = -1
    private var lastWidth = -1
    private var lastHeight = -1

    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var lastW = Float.NaN
    private var lastH = Float.NaN
    private var lastStrength = Float.NaN

    private fun obtainGroup(): ShaderGroup {
        shaderGroup?.let { return it }

        val created = ShaderGroup(
            mc.textureManager, mc.resourceManager, mc.framebuffer,
            ResourceLocation("shaders/post/blurArea.json")
        )

        resultBuffer = created.getFramebufferRaw("result")
        shaderGroup = created
        return created
    }

    private fun ensureFramebuffers(group: ShaderGroup, scaleFactor: Int, width: Int, height: Int) {
        if (buffersCreated && lastFactor == scaleFactor && lastWidth == width && lastHeight == height) {
            return
        }

        try {
            group.createBindFramebuffers(mc.displayWidth, mc.displayHeight)
            buffersCreated = true
        } catch (throwable: Throwable) {
            ClientUtils.LOGGER.error("Failed to create the blur framebuffers", throwable)
            buffersCreated = false
        }

        lastFactor = scaleFactor
        lastWidth = width
        lastHeight = height

        // Recreated framebuffers need every uniform re-applied on the next call.
        lastX = Float.NaN
        lastStrength = Float.NaN
    }

    private fun setValues(
        group: ShaderGroup, strength: Float, x: Float, y: Float, w: Float, h: Float,
        width: Float, height: Float, force: Boolean = false
    ) {
        if (!force && strength == lastStrength && lastX == x && lastY == y && lastW == w && lastH == h) {
            return
        }

        lastStrength = strength
        lastX = x
        lastY = y
        lastW = w
        lastH = h

        for (i in 0..1) {
            group.listShaders[i].shaderManager.getShaderUniform("Radius").set(strength)
            group.listShaders[i].shaderManager.getShaderUniform("BlurXY")[x] = height - y - h
            group.listShaders[i].shaderManager.getShaderUniform("BlurCoord")[w] = h
        }
    }

    fun sizeHasChanged(scaleFactor: Int, width: Int, height: Int): Boolean =
        !buffersCreated || lastFactor != scaleFactor || lastWidth != width || lastHeight != height

    /**
     * Restricts the blur passes to the given scaled rectangle plus the kernel footprint.
     * Returns true when a scissor rectangle was enabled and has to be disabled again.
     */
    private fun beginScissor(x: Float, y: Float, w: Float, h: Float, sc: ScaledResolution, radius: Float): Boolean {
        val factor = sc.scaleFactor
        val screenWidth = mc.displayWidth
        val screenHeight = mc.displayHeight

        if (factor <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return false
        }

        val pad = (ceil(radius.toDouble()).toInt() + 2) * factor
        val left = (x * factor).toInt() - pad
        val bottom = screenHeight - ((y + h) * factor).toInt() - pad
        val right = left + (w * factor).toInt() + pad * 2
        val top = bottom + (h * factor).toInt() + pad * 2

        val clipX = left.coerceAtLeast(0)
        val clipY = bottom.coerceAtLeast(0)
        val clipW = right.coerceAtMost(screenWidth) - clipX
        val clipH = top.coerceAtMost(screenHeight) - clipY

        if (clipW <= 0 || clipH <= 0) {
            return false
        }

        // Nothing to gain when the blur already covers the whole screen.
        if (clipW >= screenWidth && clipH >= screenHeight) {
            return false
        }

        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        GL11.glScissor(clipX, clipY, clipW, clipH)
        return true
    }

    private fun endScissor(active: Boolean) {
        if (active) {
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
        }
    }

    /**
     * Historically used by the HUD element borders and the ClickGui background.
     *
     * The "blurArea" pipeline renders into its own `result` framebuffer; this entry point never
     * composited that texture onto the screen (binding the main framebuffer right after
     * [ShaderGroup.loadShaderGroup] does not display the result), so every call spent two full
     * screen blur passes and produced nothing visible.
     *
     * The passes are therefore skipped: the visible frame stays exactly the same while the cost
     * (every HUD element with blur enabled and every ClickGui frame, which has
     * ClickGUI.backgroundBlur enabled by default) drops to zero.
     *
     * Use [blurArea] / [blurAreaRounded] when the blurred image should actually be displayed.
     */
    fun draw(x: Float, y: Float, width: Float, height: Float, radius: Float) {
        // Intentionally empty, see the KDoc above.
    }

    /* ------------------------------------------------------------------ *
     *  Region blur (Aerolite `me.stars.utils.BlurUtils` port)              *
     *  Used by the HUD elements and TabGUI to blur only the area they      *
     *  cover instead of the whole screen.                                  *
     * ------------------------------------------------------------------ */

    /**
     * Blurs the given rectangle and re-draws it, clipped by [triggerMethod].
     */
    fun blur(posX: Float, posY: Float, posXEnd: Float, posYEnd: Float, blurStrength: Float,
             displayClipMask: Boolean, triggerMethod: () -> Unit) {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            return
        }

        val x = minOf(posX, posXEnd)
        val y = minOf(posY, posYEnd)
        val x2 = maxOf(posX, posXEnd)
        val y2 = maxOf(posY, posYEnd)

        if (x2 - x <= 0F || y2 - y <= 0F) {
            return
        }

        // blurArea.fsh divides by Radius (1.0 / radius). With radius == 0 that is Infinity, the
        // SCurve weight becomes NaN and the whole region is written as NaN -> pure black.
        // Anything <= 0 therefore used to render as an opaque black mask instead of a blur.
        val radius = if (blurStrength <= 0F) 8F else blurStrength.coerceIn(1F, 30F)

        val sc = ScaledResolution(mc)
        val scaleFactor = sc.scaleFactor
        val width = sc.scaledWidth
        val height = sc.scaledHeight

        val group = obtainGroup()
        val result = resultBuffer ?: return

        ensureFramebuffers(group, scaleFactor, width, height)
        setValues(group, radius, x, y, x2 - x, y2 - y, width.toFloat(), height.toFloat())

        val scissor = beginScissor(x, y, x2 - x, y2 - y, sc, radius)

        try {
            group.mainFramebuffer.bindFramebuffer(true)
            group.loadShaderGroup(mc.timer.renderPartialTicks)
            mc.framebuffer.bindFramebuffer(true)

            Stencil.write(displayClipMask)
            triggerMethod()

            Stencil.erase(true)
            GlStateManager.enableBlend()
            GlStateManager.blendFunc(770, 771)
            GlStateManager.pushMatrix()
            GlStateManager.colorMask(true, true, true, false)
            GlStateManager.disableDepth()
            GlStateManager.depthMask(false)
            GlStateManager.enableTexture2D()
            GlStateManager.disableLighting()
            GlStateManager.disableAlpha()
            result.bindFramebufferTexture()
            GlStateManager.color(1F, 1F, 1F, 1F)

            val f2 = result.framebufferWidth.toDouble() / result.framebufferTextureWidth.toDouble()
            val f3 = result.framebufferHeight.toDouble() / result.framebufferTextureHeight.toDouble()

            val tessellator = Tessellator.getInstance()
            val worldRenderer = tessellator.worldRenderer
            worldRenderer.begin(7, DefaultVertexFormats.POSITION_TEX_COLOR)
            worldRenderer.pos(0.0, height.toDouble(), 0.0).tex(0.0, 0.0).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(width.toDouble(), height.toDouble(), 0.0).tex(f2, 0.0).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(width.toDouble(), 0.0, 0.0).tex(f2, f3).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(0.0, 0.0, 0.0).tex(0.0, f3).color(255, 255, 255, 255).endVertex()
            tessellator.draw()

            result.unbindFramebufferTexture()
            GlStateManager.enableDepth()
            GlStateManager.depthMask(true)
            GlStateManager.colorMask(true, true, true, true)
            GlStateManager.popMatrix()
            GlStateManager.disableBlend()
        } finally {
            endScissor(scissor)
            Stencil.dispose()
        }

        GlStateManager.enableAlpha()
    }

    /** Blurs a rectangular area (square corners). */
    fun blurArea(x: Float, y: Float, x2: Float, y2: Float, blurStrength: Float) =
        blur(x, y, x2, y2, blurStrength, false) {
            GlStateManager.enableBlend()
            GlStateManager.disableTexture2D()
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)
            RenderUtils.quickDrawRect(x, y, x2, y2)
            GlStateManager.enableTexture2D()
            GlStateManager.disableBlend()
        }

    /** Blurs a rounded rectangular area. */
    fun blurAreaRounded(x: Float, y: Float, x2: Float, y2: Float, rad: Float, blurStrength: Float) =
        blur(x, y, x2, y2, blurStrength, false) {
            GlStateManager.enableBlend()
            GlStateManager.disableTexture2D()
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)
            RenderUtils.fastRoundedRect(x, y, x2, y2, rad)
            GlStateManager.enableTexture2D()
            GlStateManager.disableBlend()
        }
}
