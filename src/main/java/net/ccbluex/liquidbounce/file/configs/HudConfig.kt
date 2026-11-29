/*
 * LiquidBounce Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/CCBlueX/LiquidBounce/
 */
package net.ccbluex.liquidbounce.file.configs

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.file.FileConfig
import net.ccbluex.liquidbounce.ui.client.hud.HUD
import net.ccbluex.liquidbounce.ui.client.hud.element.Side
import net.ccbluex.liquidbounce.utils.client.ClientUtils
import net.ccbluex.liquidbounce.utils.io.json
import net.ccbluex.liquidbounce.utils.io.jsonArray
import net.ccbluex.liquidbounce.utils.io.readJson
import net.ccbluex.liquidbounce.utils.io.writeJson
import net.ccbluex.liquidbounce.value.FontValue
import java.io.File
import java.io.IOException

class HudConfig(file: File) : FileConfig(file) {

    override fun loadDefault() {
        LiquidBounce.hud = HUD.createDefault()
    }

    /**
     * Load config from file
     *
     * @throws IOException
     */
    @Throws(IOException::class)
    override fun loadConfig() {
        val jsonArray = file.readJson() as? JsonArray ?: return

        val hud = LiquidBounce.hud
        hud.clearElements()

        try {
            for (jsonObject in jsonArray) {
                if (jsonObject !is JsonObject)
                    continue

                if (!jsonObject.has("Type"))
                    continue

                val type = jsonObject["Type"].asString

                try {
                    val elementClass = HUD.elements.find { it.newInstance().name == type }

                    if (elementClass == null) {
                        ClientUtils.LOGGER.warn("Unrecognized HUD element: '$type'")
                        continue
                    }

                    val element = elementClass.newInstance()

                    element.x = jsonObject["X"].asDouble
                    element.y = jsonObject["Y"].asDouble
                    element.scale = jsonObject["Scale"].asFloat
                    element.side = Side(
                        Side.Horizontal.getByName(jsonObject["HorizontalFacing"].asString) ?: Side.Horizontal.RIGHT,
                        Side.Vertical.getByName(jsonObject["VerticalFacing"].asString) ?: Side.Vertical.UP
                    )

                    for (value in element.values) {
                        if (jsonObject.has(value.name))
                            value.fromJson(jsonObject[value.name])
                    }

                    // Support for old HUD files
                    if (jsonObject.has("font"))
                        element.values.find { it is FontValue }?.fromJson(jsonObject["font"])

                    hud.addElement(element)
                } catch (e: Exception) {
                    ClientUtils.LOGGER.error("Error while loading custom HUD element '$type' from config.", e)
                }
            }

        } catch (e: Exception) {
            ClientUtils.LOGGER.error("Error while loading custom hud config.", e)
            LiquidBounce.hud = HUD.createDefault()
        }
    }

    /**
     * Save config to file
     *
     * @throws IOException
     */
    @Throws(IOException::class)
    override fun saveConfig() {
        val jsonArray = jsonArray {
            for (element in LiquidBounce.hud.elements) {
                // Values are keyed by name, so two values with the same name in one element would
                // silently overwrite each other (that is how the Scoreboard "Blur" checkbox used to
                // be reset by the generic element "Blur" slider).
                val usedNames = HashSet<String>()

                +json {
                    "Type" to element.name
                    "X" to element.x
                    "Y" to element.y
                    "Scale" to element.scale
                    "HorizontalFacing" to element.side.horizontal.sideName
                    "VerticalFacing" to element.side.vertical.sideName

                    element.values.forEach {
                        if (!usedNames.add(it.name)) {
                            ClientUtils.LOGGER.warn(
                                "[HUD] Element '${element.name}' has duplicate value name '${it.name}'; the later value overwrites the earlier one in hud.json."
                            )
                        }

                        it.name to it.toJson()
                    }
                }
            }
        }

        file.writeJson(jsonArray)
    }
}
