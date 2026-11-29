/*
 * FDPClient Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge by LiquidBounce.
 * https://github.com/UnlegitMC/FDPClient/
 */
package net.ccbluex.liquidbounce.ui.client.hud.element

import net.ccbluex.liquidbounce.injection.access.StaticStorage
import net.ccbluex.liquidbounce.utils.ClassUtils
import net.ccbluex.liquidbounce.utils.MinecraftInstance
import net.ccbluex.liquidbounce.utils.render.BlurUtils
import net.ccbluex.liquidbounce.utils.render.RenderUtils
import net.ccbluex.liquidbounce.value.FloatValue
import net.ccbluex.liquidbounce.value.ListValue
import net.ccbluex.liquidbounce.value.Value
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * CustomHUD element
 */
abstract class Element(
    var x: Double = 2.0,
    var y: Double = 2.0,
    var scale: Float = 1F,
    var side: Side = Side.default()
) : MinecraftInstance() {

    companion object {
        /**
         * Maximum number of gradient colors supported by gradient-enabled elements
         * (FDPClient compatibility). Mirrors [Side.Companion.MAX_GRADIENT_COLORS].
         */
        const val MAX_GRADIENT_COLORS = 10
    }

    val info = javaClass.getAnnotation(ElementInfo::class.java)
            ?: throw IllegalArgumentException("Passed element with missing element info")

    val name: String
        get() = info.name

    var renderX: Double
        get() = when (side.horizontal) {
            Side.Horizontal.LEFT -> x
            Side.Horizontal.MIDDLE -> (StaticStorage.scaledResolution.scaledWidth / 2) - x
            Side.Horizontal.RIGHT -> StaticStorage.scaledResolution.scaledWidth - x
        }
        set(value) = when (side.horizontal) {
            Side.Horizontal.LEFT -> {
                x += value
            }
            Side.Horizontal.MIDDLE, Side.Horizontal.RIGHT -> {
                x -= value
            }
        }

    var renderY: Double
        get() = when (side.vertical) {
            Side.Vertical.UP -> y
            Side.Vertical.MIDDLE -> (StaticStorage.scaledResolution.scaledHeight / 2) - y
            Side.Vertical.DOWN -> StaticStorage.scaledResolution.scaledHeight - y
        }
        set(value) = when (side.vertical) {
            Side.Vertical.UP -> {
                y += value
            }
            Side.Vertical.MIDDLE, Side.Vertical.DOWN -> {
                y -= value
            }
        }

    var border: Border? = null

    var drag = false
    var prevMouseX = 0F
    var prevMouseY = 0F

    protected val blurValue = FloatValue("Blur", 0f, 0f, 100f).displayable { info.blur }

    /**
     * Blur style used by [blurValue]: "Normal" is the plain gaussian blur, "LiquidGlass" bends the
     * blurred image at the border like a glass slab (refraction + dispersion + rim light).
     */
    protected val blurStyleValue = ListValue("Blur-Style", BlurUtils.BlurStyle.names, "Normal")
        .displayable { info.blur && blurValue.get() > 0f }

    /**
     * How strongly the glass border bends the image, in percent. Only shown for the LiquidGlass
     * style; 0% gives a flat, non-refracting slab.
     */
    protected val blurRefractValue = FloatValue("Blur-Refract", 100f, 0f, 300f)
        .displayable { info.blur && blurValue.get() > 0f && usesLiquidGlass() }

    private fun usesLiquidGlass() =
        blurStyleValue.get().equals(BlurUtils.BlurStyle.LIQUID_GLASS.displayName, ignoreCase = true)

    /** Refraction multiplier handed to [BlurUtils]. */
    protected val blurRefraction: Float
        get() = blurRefractValue.get() / 100f

    /**
     * Get all values of element
     */
    open val values: List<Value<*>>
        get() = ClassUtils.getValues(this.javaClass, this).toMutableList().also {
            it.add(blurValue)
            it.add(blurStyleValue)
            it.add(blurRefractValue)
        }

    /**
     * Called when element created
     */
    open fun createElement() = true

    /**
     * Called when element destroyed
     */
    open fun destroyElement() {}

    open fun animate(target: Double, current: Double, speed: Double): Double {
        var current = current
        var speed = speed
        val larger: Boolean
        larger = target > current
        val bl = larger
        if (speed < 0.0) {
            speed = 0.0
        } else if (speed > 1.0) {
            speed = 1.0
        }
        val dif = Math.max(target, current) - Math.min(target, current)
        var factor = dif * speed
        if (factor < 0.1) {
            factor = 0.1
        }
        current = if (larger) factor.let { current += it; current } else factor.let { current -= it; current }
        return current
    }

    /**
     * Draw element
     */
    abstract fun drawElement(partialTicks: Float): Border?

    /**
     * Update element
     */
    open fun updateElement() {}

    /**
     * Check if [x] and [y] is in element border
     */
    open fun isInBorder(x: Double, y: Double): Boolean {
        val border = border ?: return false

        val minX = min(border.x, border.x2)
        val minY = min(border.y, border.y2)

        val maxX = max(border.x, border.x2)
        val maxY = max(border.y, border.y2)

        return minX <= x && minY <= y && maxX >= x && maxY >= y
    }

    /**
     * render a blur effect at the boarder
     */
    open fun drawBoarderBlur(blurRadius: Float = blurValue.get()) {
        if (border == null || blurRadius == 0f || border!!.size == 0f) {
            return
        }

        val posX = this.renderX.toFloat() + border!!.x.coerceAtMost(border!!.x2)
        val posY = this.renderY.toFloat() + border!!.y.coerceAtMost(border!!.y2)
        val width = abs(border!!.x2 - border!!.x)
        val height = abs(border!!.y2 - border!!.y)

        BlurUtils.blurArea(
            posX * scale, posY * scale, (posX + width) * scale, (posY + height) * scale,
            blurRadius, BlurUtils.BlurStyle.fromName(blurStyleValue.get()), blurRefraction
        )
    }

    protected fun blur(x: Float, y: Float, x2: Float, y2: Float) {
        if (blurValue.get() == 0f) {
            return
        }

        val posX = (renderX + (x.coerceAtMost(x2))).toFloat() * scale
        val posY = (renderY + (y.coerceAtMost(y2))).toFloat() * scale

        BlurUtils.blurArea(
            posX, posY, posX + abs(x2 - x) * scale, posY + abs(y2 - y) * scale,
            blurValue.get(), BlurUtils.BlurStyle.fromName(blurStyleValue.get()), blurRefraction
        )
    }

    /**
     * Called when mouse clicked
     */
    open fun handleMouseClick(x: Double, y: Double, mouseButton: Int) {}

    /**
     * Called when key pressed
     */
    open fun handleKey(c: Char, keyCode: Int) {}
}

/**
 * Element info
 */
@kotlin.annotation.Retention(AnnotationRetention.RUNTIME)
annotation class ElementInfo(val name: String, val blur: Boolean = false)

/**
 * CustomHUD Side
 *
 * Allows to change default x and y position by side
 */
class Side(var horizontal: Horizontal, var vertical: Vertical) {

    companion object {

        /**
         * Default element side
         */
        fun default() = Side(Horizontal.LEFT, Vertical.UP)

        /**
         * Maximum number of gradient colors supported by gradient-enabled elements
         * (FDPClient compatibility).
         */
        const val MAX_GRADIENT_COLORS = 10
    }

    /**
     * Horizontal side
     */
    enum class Horizontal(val sideName: String) {

        LEFT("Left"),
        MIDDLE("Middle"),
        RIGHT("Right");

        companion object {
            fun getByName(name: String) = values().find { it.sideName == name }
        }
    }

    /**
     * Vertical side
     */
    enum class Vertical(val sideName: String) {

        UP("Up"),
        MIDDLE("Middle"),
        DOWN("Down");

        companion object {
            fun getByName(name: String) = values().find { it.sideName == name }
        }
    }
}

/**
 * Border of element
 */
data class Border(val x: Float, val y: Float, val x2: Float, val y2: Float) {

    val size = abs(x2 - x) * abs(y2 - y)

    fun draw() = if (!(x == 0f && y == 0f && x2 == 0f && y2 == 0f)) RenderUtils.drawBorderedRect(x, y, x2, y2, 3F, Int.MIN_VALUE, 0) else {}
}