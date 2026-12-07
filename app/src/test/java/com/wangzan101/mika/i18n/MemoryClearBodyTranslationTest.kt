package com.wangzan101.mika.i18n

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * 「全部清除」的第一道确认(`memory_clear_body`)以前只写了记忆、技能和草稿,漏了实际也会删掉的
 * 画像、跨会话任务摘要、App 知识和屏图(见 [com.wangzan101.mika.memory.MemoryRuntime.wipeAll])。
 * 这里按语言把这四类逐个查一遍:条目数和占位符都对得上、内容却少写了一类的时候,[StringResourcesTest] 查不出来。
 *
 * 操作路线存在别处(`files/routes`),由「记忆与数据 › 记住的操作路线 › 全部清除」单独清,这句话里不该提它。
 */
class MemoryClearBodyTranslationTest {
    private val name = "memory_clear_body"

    /** 语言文件夹 → 这四类在该语言译文里的说法(与同一份资源里既有的译名一致)。 */
    private val required = mapOf(
        "values" to listOf("profile", "task", "app knowledge", "screen map"),
        "values-zh" to listOf("画像", "任务", "App 知识", "屏图"),
        "values-b+zh+Hant" to listOf("畫像", "任務", "App 知識", "屏圖"),
        "values-ja" to listOf("プロフィール", "タスク", "アプリの知識", "画面マップ"),
        "values-ko" to listOf("프로필", "작업", "앱 지식", "화면 지도"),
        "values-es" to listOf("perfil", "tareas", "conocimiento de apps", "mapas de pantallas"),
        "values-pt" to listOf("perfil", "tarefas", "conhecimento sobre apps", "mapas de telas"),
        "values-ru" to listOf("профиль", "задач", "знания о приложениях", "карты экранов"),
        "values-tr" to listOf("profiliniz", "görev", "uygulama bilgisi", "ekran haritaları"),
        "values-ar" to listOf("ملفك الشخصي", "المهام", "معرفة التطبيقات", "خرائط الشاشات"),
        "values-fa" to listOf("نمایه", "کارهای", "دانش برنامه", "نقشه‌های صفحه"),
        // 印尼语的资源文件夹沿用安卓的旧语言代码 in
        "values-in" to listOf("profil", "tugas", "pengetahuan aplikasi", "peta layar"),
        "values-vi" to listOf("hồ sơ", "tác vụ", "kiến thức ứng dụng", "bản đồ màn hình"),
    )

    private val locales = mapOf(
        "values" to Locale.ENGLISH,
        "values-zh" to Locale.SIMPLIFIED_CHINESE,
        "values-b+zh+Hant" to Locale.TRADITIONAL_CHINESE,
        "values-ja" to Locale.JAPANESE,
        "values-ko" to Locale.KOREAN,
        "values-es" to Locale.forLanguageTag("es"),
        "values-pt" to Locale.forLanguageTag("pt"),
        "values-ru" to Locale.forLanguageTag("ru"),
        "values-tr" to Locale.forLanguageTag("tr"),
        "values-ar" to Locale.forLanguageTag("ar"),
        "values-fa" to Locale.forLanguageTag("fa"),
        "values-in" to Locale.forLanguageTag("id"),
        "values-vi" to Locale.forLanguageTag("vi"),
    )

    private val en = ResFileTexts.english

    @Test
    fun everyLanguageNamesProfileTasksAppKnowledgeAndScreenMaps() {
        val missing = required.flatMap { (folder, words) ->
            val body = ResFileTexts(folder, locales.getValue(folder)).strings.getValue(name).lowercase()
            words.filterNot { it.lowercase() in body }.map { "$folder/$it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun noLanguageClaimsRoutesAreDeleted() {
        val claimed = locales.keys.filter { folder ->
            val texts = ResFileTexts(folder, locales.getValue(folder))
            texts.strings.getValue("settings_routes").lowercase() in texts.strings.getValue(name).lowercase()
        }
        assertEquals(emptyList<String>(), claimed)
    }

    @Test
    fun noLanguageLeavesTheEnglishSentenceBehind() {
        val english = en.strings.getValue(name)
        val left = locales.keys.filter { it != "values" && ResFileTexts(it, locales.getValue(it)).strings[name] == english }
        assertEquals(emptyList<String>(), left)
    }
}
