package com.songguomusic.app.ui.glass

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull

/** User-facing values are in dp, seconds, or unitless ratios, never physical pixels. */
@Serializable enum class GlassMaterial { CLEAR, REGULAR }
@Serializable enum class GlassAppearance { AUTO, LIGHT, DARK }
@Serializable enum class GlassComponent {
    GLOBAL, TAB_BAR, MINI_PLAYER, PLAYER_CONTROLS, SLIDER, SWITCH, OTHER;

    val displayName: String get() = when (this) {
        GLOBAL -> "全局配置"
        TAB_BAR -> "底部 Tab bar"
        MINI_PLAYER -> "迷你播放器"
        PLAYER_CONTROLS -> "播放页控件"
        SLIDER -> "滑块"
        SWITCH -> "开关"
        OTHER -> "其他玻璃组件"
    }
}

@Serializable
data class GlassParameters(
    val material: GlassMaterial = GlassMaterial.CLEAR,
    val appearance: GlassAppearance = GlassAppearance.AUTO,
    val refractionDp: Float = 60f,
    val opacity: Float = 1f,
    val tintArgb: Long = 0xFFFFFFFFL,
    val tintAmount: Float = 0f,
    val blurDp: Float = 7.33f,
    val extraBlurDp: Float = 23f,
    val extraBlurMix: Float = .34f,
    val edgeDepthDp: Float = 20f,
    val highlightIntensity: Float = 1f,
    val highlightWidthDp: Float = .9f,
    val softGlowDp: Float = 4.5f,
    val darkOutline: Float = 0f,
    val cornerRadiusDp: Float = 24f,
    val cornerSmoothing: Float = .8125f,
    val pressScale: Float = 1.16f,
    val pressGrowthDp: Float = 8f,
    val velocityStretch: Float = .00035f,
    val maxVelocityStretch: Float = .2f,
    val springResponseSeconds: Float = .24f,
    val springBounce: Float = .2f,
    val releaseResponseSeconds: Float = .5f,
    val releaseBounce: Float = .42f,
    val dragResponseSeconds: Float = .18f,
    val dragBounce: Float = 0f,
    val glowIntensity: Float = 1f,
    val controlTransitionMs: Float = 200f,
    val progressiveBlurDp: Float = 20f,
    val progressiveHeightDp: Float = 96f,
) {
    fun validate(): GlassParameters {
        GlassParameter.entries.forEach { it.requireValid(it.get(this)) }
        require(tintArgb in 0L..0xFFFFFFFFL) { "染色必须是 8 位 ARGB 颜色" }
        return this
    }
}

/** One override replaces a complete parameter set; removing it restores live global inheritance. */
@Serializable
data class GlassConfiguration(
    val global: GlassParameters = GlassParameters(),
    val overrides: Map<GlassComponent, GlassParameters> = emptyMap(),
) {
    fun effective(component: GlassComponent): GlassParameters = overrides[component] ?: global
    fun isOverridden(component: GlassComponent): Boolean = component != GlassComponent.GLOBAL && component in overrides
    fun validate(): GlassConfiguration {
        global.validate()
        require(GlassComponent.GLOBAL !in overrides) { "全局配置不能作为组件覆盖" }
        overrides.values.forEach(GlassParameters::validate)
        return this
    }
}

// Null retains incumbent behavior in isolated legacy fixtures; AppRoot always provides the live document.
val LocalGlassConfiguration = staticCompositionLocalOf<GlassConfiguration?> { null }
val LocalGlassComponent = staticCompositionLocalOf { GlassComponent.OTHER }

/** Original Demo optics and component motion, using the music app's own content. */
fun referenceGlassConfiguration(
    material: GlassMaterial = GlassMaterial.CLEAR,
    appearance: GlassAppearance = GlassAppearance.AUTO,
): GlassConfiguration {
    val dark = appearance == GlassAppearance.DARK
    val original = GlassParameters(
        material = material, appearance = appearance,
        extraBlurDp = if (dark) 21.8f else 23f,
        extraBlurMix = if (dark) .65f else .34f,
        darkOutline = 1f,
    )
    return GlassConfiguration(original, mapOf(
        GlassComponent.TAB_BAR to original.copy(cornerRadiusDp = 19f, springResponseSeconds = .4f, springBounce = .16f),
        GlassComponent.MINI_PLAYER to original.copy(material = GlassMaterial.REGULAR, refractionDp = 18f, cornerRadiusDp = 23f),
        GlassComponent.PLAYER_CONTROLS to original.copy(cornerRadiusDp = 38f),
        GlassComponent.SLIDER to original.copy(material = GlassMaterial.CLEAR, refractionDp = 5f, cornerRadiusDp = 15.5f,
            velocityStretch = .0007f, maxVelocityStretch = .28f),
        GlassComponent.SWITCH to original.copy(material = GlassMaterial.CLEAR, refractionDp = 7.75f, cornerRadiusDp = 25f,
            velocityStretch = .0007f, maxVelocityStretch = .28f, springResponseSeconds = .47f, springBounce = .3f),
    ))
}

/** Music defaults adapt only the Tab capsule; the four original Demo presets stay intact. */
fun appGlassConfiguration(): GlassConfiguration {
    val reference = referenceGlassConfiguration()
    return reference.copy(overrides = reference.overrides + (GlassComponent.TAB_BAR to
        reference.effective(GlassComponent.TAB_BAR).copy(refractionDp = 20f, cornerRadiusDp = 32f)))
}

@Serializable
data class GlassNamedPreset(val name: String, val configuration: GlassConfiguration) {
    fun validate(): GlassNamedPreset {
        require(name.isNotBlank() && name == name.trim() && name.length <= 48 && name.none { it.isISOControl() }) {
            "预设名称须为 1–48 个字符，不能包含控制字符"
        }
        configuration.validate()
        return this
    }
}

@Serializable
data class GlassTuningDocument(
    val schemaVersion: Int = 2,
    val configuration: GlassConfiguration = appGlassConfiguration(),
    val presets: List<GlassNamedPreset> = originalGlassPresets(),
) {
    fun validate(): GlassTuningDocument {
        require(schemaVersion in 1..2) { "不支持的液态玻璃配置版本" }
        configuration.validate()
        require(presets.size <= 64) { "最多保存 64 个预设" }
        presets.forEach(GlassNamedPreset::validate)
        require(presets.map { it.name }.distinct().size == presets.size) { "预设名称不能重复" }
        return this
    }
}

fun originalGlassPresets(): List<GlassNamedPreset> = listOf(
    GlassNamedPreset("参考 Demo · Clear 明亮", referenceGlassConfiguration(GlassMaterial.CLEAR, GlassAppearance.LIGHT)),
    GlassNamedPreset("参考 Demo · Clear 深色", referenceGlassConfiguration(GlassMaterial.CLEAR, GlassAppearance.DARK)),
    GlassNamedPreset("参考 Demo · Regular 明亮", referenceGlassConfiguration(GlassMaterial.REGULAR, GlassAppearance.LIGHT)),
    GlassNamedPreset("参考 Demo · Regular 深色", referenceGlassConfiguration(GlassMaterial.REGULAR, GlassAppearance.DARK)),
)

data class GlassStoredDocumentRead(val document: GlassTuningDocument, val requiresMigrationWrite: Boolean)

/**
 * Upgrade storage only, never explicit JSON imports or saved named presets.
 * A schema-1 live Tab's old defaults become 20dp optics and a 64dp-high capsule;
 * custom values, all other components, the global parameters and presets survive.
 */
fun migrateStoredGlassDocument(document: GlassTuningDocument): GlassTuningDocument {
    document.validate()
    if (document.schemaVersion != 1) return document
    val configuration = document.configuration
    val oldTab = configuration.effective(GlassComponent.TAB_BAR)
    val nextTab = oldTab.copy(
        refractionDp = if (oldTab.refractionDp == 60f) 20f else oldTab.refractionDp,
        cornerRadiusDp = if (oldTab.cornerRadiusDp == 19f) 32f else oldTab.cornerRadiusDp,
    )
    val nextConfiguration = if (nextTab == oldTab) configuration else configuration.copy(
        overrides = configuration.overrides + (GlassComponent.TAB_BAR to nextTab))
    return document.copy(schemaVersion = 2, configuration = nextConfiguration).validate()
}

object GlassConfigJson {
    const val MAX_BYTES = 256 * 1024
    private val json = Json { encodeDefaults = true; prettyPrint = true; ignoreUnknownKeys = false; isLenient = false }
    fun encode(document: GlassTuningDocument): String {
        val encoded = json.encodeToString(GlassTuningDocument.serializer(), document.validate())
        require(encoded.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "配置总大小不能超过 256 KiB，请减少自定义预设" }
        return encoded
    }
    fun decode(text: String): GlassTuningDocument {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "JSON 不能超过 256 KiB" }
        val root = json.parseToJsonElement(text).jsonObject
        val version = root["schemaVersion"]?.jsonPrimitive?.intOrNull
        require(version == 1 || version == 2) { "JSON 须包含支持的 schemaVersion: 1 或 2" }
        require("configuration" in root) { "JSON 缺少 configuration" }
        return json.decodeFromString(GlassTuningDocument.serializer(), text).validate()
    }
    fun decodeStoredWithMigration(text: String?): GlassStoredDocumentRead {
        val decoded = text?.let { runCatching { decode(it) }.getOrNull() }
            ?: return GlassStoredDocumentRead(GlassTuningDocument(), false)
        return GlassStoredDocumentRead(migrateStoredGlassDocument(decoded), decoded.schemaVersion == 1)
    }
    fun decodeStored(text: String?): GlassTuningDocument = decodeStoredWithMigration(text).document
}

/** Central ranges and setters are shared by import validation, sliders, and exact inputs. */
enum class GlassParameter(
    val label: String, val unit: String, val minimum: Float, val maximum: Float,
    val group: String, val regularOnly: Boolean = false,
) {
    REFRACTION("折射强度", "dp", 0f, 90f, "材质"),
    OPACITY("透明度", "比例", 0f, 1f, "材质"),
    TINT_AMOUNT("染色混合量", "比例", 0f, 1f, "材质"),
    BLUR("基础模糊", "dp", 0f, 40f, "磨砂", true),
    EXTRA_BLUR("额外模糊层强度", "dp", 0f, 60f, "磨砂", true),
    EXTRA_MIX("额外模糊混合量", "比例", 0f, 1f, "磨砂", true),
    EDGE_DEPTH("折射深度", "dp", 1f, 60f, "边缘"),
    HIGHLIGHT("高光强度", "倍", 0f, 3f, "边缘"),
    HIGHLIGHT_WIDTH("高光宽度", "dp", .1f, 8f, "边缘"),
    SOFT_GLOW("柔光范围", "dp", 0f, 30f, "边缘"),
    DARK_OUTLINE("暗描边强度", "比例", 0f, 1f, "边缘"),
    RADIUS("圆角半径", "dp", 0f, 80f, "形状"),
    SMOOTHING("连续圆角平滑度", "比例", 0f, 1f, "形状"),
    PRESS_SCALE("按压放大上限", "倍", 1f, 1.2f, "动效"),
    PRESS_GROWTH("按压尺寸增量", "dp", 0f, 24f, "动效"),
    STRETCH("速度拉伸", "s/dp", 0f, .001f, "动效"),
    MAX_STRETCH("最大拉伸", "比例", 0f, .4f, "动效"),
    RESPONSE("弹簧响应", "s", .08f, 1.2f, "动效"),
    BOUNCE("弹簧回弹", "比例", 0f, .8f, "动效"),
    RELEASE_RESPONSE("释放响应", "s", .08f, 1.2f, "动效"),
    RELEASE_BOUNCE("释放回弹", "比例", 0f, .8f, "动效"),
    DRAG_RESPONSE("拖动跟随响应", "s", .08f, 1.2f, "动效"),
    DRAG_BOUNCE("拖动跟随回弹", "比例", 0f, .8f, "动效"),
    GLOW("触摸光晕强度", "倍", 0f, 3f, "动效"),
    CONTROL_TRANSITION("滑块和开关玻璃化过渡", "ms", 0f, 600f, "动效"),
    PROGRESSIVE_BLUR("最大渐进模糊", "dp", 0f, 60f, "渐进模糊"),
    PROGRESSIVE_HEIGHT("渐变区域高度", "dp", 0f, 400f, "渐进模糊");

    fun requireValid(value: Float) {
        require(value.isFinite() && value in minimum..maximum) { "$label 须为 $minimum–$maximum $unit" }
    }
    fun get(p: GlassParameters): Float = when (this) {
        REFRACTION -> p.refractionDp; OPACITY -> p.opacity; TINT_AMOUNT -> p.tintAmount
        BLUR -> p.blurDp; EXTRA_BLUR -> p.extraBlurDp; EXTRA_MIX -> p.extraBlurMix
        EDGE_DEPTH -> p.edgeDepthDp; HIGHLIGHT -> p.highlightIntensity; HIGHLIGHT_WIDTH -> p.highlightWidthDp
        SOFT_GLOW -> p.softGlowDp; DARK_OUTLINE -> p.darkOutline; RADIUS -> p.cornerRadiusDp; SMOOTHING -> p.cornerSmoothing
        PRESS_SCALE -> p.pressScale; PRESS_GROWTH -> p.pressGrowthDp; STRETCH -> p.velocityStretch; MAX_STRETCH -> p.maxVelocityStretch
        RESPONSE -> p.springResponseSeconds; BOUNCE -> p.springBounce
        RELEASE_RESPONSE -> p.releaseResponseSeconds; RELEASE_BOUNCE -> p.releaseBounce
        DRAG_RESPONSE -> p.dragResponseSeconds; DRAG_BOUNCE -> p.dragBounce
        GLOW -> p.glowIntensity; CONTROL_TRANSITION -> p.controlTransitionMs
        PROGRESSIVE_BLUR -> p.progressiveBlurDp; PROGRESSIVE_HEIGHT -> p.progressiveHeightDp
    }
    fun set(p: GlassParameters, value: Float): GlassParameters {
        requireValid(value)
        return when (this) {
            REFRACTION -> p.copy(refractionDp = value); OPACITY -> p.copy(opacity = value); TINT_AMOUNT -> p.copy(tintAmount = value)
            BLUR -> p.copy(blurDp = value); EXTRA_BLUR -> p.copy(extraBlurDp = value); EXTRA_MIX -> p.copy(extraBlurMix = value)
            EDGE_DEPTH -> p.copy(edgeDepthDp = value); HIGHLIGHT -> p.copy(highlightIntensity = value)
            HIGHLIGHT_WIDTH -> p.copy(highlightWidthDp = value); SOFT_GLOW -> p.copy(softGlowDp = value)
            DARK_OUTLINE -> p.copy(darkOutline = value); RADIUS -> p.copy(cornerRadiusDp = value); SMOOTHING -> p.copy(cornerSmoothing = value)
            PRESS_SCALE -> p.copy(pressScale = value); PRESS_GROWTH -> p.copy(pressGrowthDp = value)
            STRETCH -> p.copy(velocityStretch = value); MAX_STRETCH -> p.copy(maxVelocityStretch = value)
            RESPONSE -> p.copy(springResponseSeconds = value); BOUNCE -> p.copy(springBounce = value)
            RELEASE_RESPONSE -> p.copy(releaseResponseSeconds = value); RELEASE_BOUNCE -> p.copy(releaseBounce = value)
            DRAG_RESPONSE -> p.copy(dragResponseSeconds = value); DRAG_BOUNCE -> p.copy(dragBounce = value)
            GLOW -> p.copy(glowIntensity = value); CONTROL_TRANSITION -> p.copy(controlTransitionMs = value)
            PROGRESSIVE_BLUR -> p.copy(progressiveBlurDp = value); PROGRESSIVE_HEIGHT -> p.copy(progressiveHeightDp = value)
        }
    }
}
