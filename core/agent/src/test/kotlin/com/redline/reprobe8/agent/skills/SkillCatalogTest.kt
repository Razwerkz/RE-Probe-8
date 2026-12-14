package com.redline.reprobe8.agent.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillCatalogTest {

    @Test
    fun `parses frontmatter and body into a skill`() {
        val skill = SkillParser.parse(
            sourcePath = "ble-gatt.md",
            markdown = """
                ---
                name: ble-gatt
                description: GATT enumeration on BLE peripherals
                metadata:
                  when_to_use: BLE GATT service and characteristic enumeration
                  tags: ble, gatt, bluetooth
                ---
                # BLE GATT

                Enumerate services and characteristics.
            """.trimIndent(),
        )!!

        assertEquals("ble-gatt", skill.id)
        assertEquals("ble-gatt", skill.name)
        assertEquals("GATT enumeration on BLE peripherals", skill.description)
        assertEquals("BLE GATT service and characteristic enumeration", skill.whenToUse)
        assertEquals(listOf("ble", "gatt", "bluetooth"), skill.tags)
        assertEquals("ble-gatt.md", skill.sourcePath)
        assertTrue(skill.body.contains("Enumerate services"))
        assertTrue(!skill.body.contains("description:"))
    }

    @Test
    fun `malformed or missing frontmatter returns null without throwing`() {
        assertNull(SkillParser.parse("plain.md", "# No frontmatter here"))
        assertNull(SkillParser.parse("unclosed.md", "---\nname: broken\n# no closing delimiter"))
        assertNull(SkillParser.parse("empty.md", ""))
    }

    @Test
    fun `missing optional frontmatter fields fall back safely`() {
        val skill = SkillParser.parse(
            sourcePath = "untitled.md",
            markdown = "---\ndescription: A skill with no name\n---\nBody",
        )!!

        assertEquals("untitled", skill.name)
        assertEquals("A skill with no name", skill.description)
        assertEquals("", skill.whenToUse)
        assertEquals(emptyList<String>(), skill.tags)
    }

    @Test
    fun `search ranks name and tags and returns relevant skills`() {
        val catalog = SkillCatalog(
            listOf(
                skill(
                    name = "ble-gatt",
                    description = "GATT enumeration on BLE peripherals",
                    whenToUse = "BLE GATT service and characteristic enumeration",
                    tags = listOf("ble", "gatt", "bluetooth"),
                ),
                skill(
                    name = "mobile-android",
                    description = "Android APK pentest workflow",
                    whenToUse = "android apk jadx apktool frida",
                    tags = listOf("android", "apk", "mobile"),
                ),
                skill(
                    name = "passive-recon",
                    description = "Passive network reconnaissance",
                    whenToUse = "dns whois certificate transparency",
                    tags = listOf("recon", "passive", "osint"),
                ),
            ),
        )

        assertEquals("ble-gatt", catalog.search("ble gatt").first().name)
        assertEquals("mobile-android", catalog.search("android apk").first().name)
        assertTrue(catalog.search("quantum blender").isEmpty())
        assertEquals(
            listOf("ble-gatt", "mobile-android", "passive-recon"),
            catalog.all().map { it.name },
        )
    }

    private fun skill(
        name: String,
        description: String,
        whenToUse: String,
        tags: List<String>,
    ) = Skill(
        id = name,
        name = name,
        description = description,
        whenToUse = whenToUse,
        tags = tags,
        sourcePath = "$name.md",
        body = "Body of $name",
    )
}
