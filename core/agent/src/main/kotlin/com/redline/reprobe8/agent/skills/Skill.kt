package com.redline.reprobe8.agent.skills

data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val whenToUse: String,
    val tags: List<String>,
    val sourcePath: String,
    val body: String,
)

object SkillParser {

    fun parse(sourcePath: String, markdown: String): Skill? {
        if (markdown.isBlank()) return null
        val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.lines()
        if (lines.firstOrNull()?.trim() != "---") return null
        val closingIndex = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
            ?: return null
        val frontmatter = lines.subList(1, closingIndex)
        val body = lines.drop(closingIndex + 1).joinToString("\n").trim()

        val fields = mutableMapOf<String, String>()
        val tags = mutableListOf<String>()
        var listKey: String? = null

        for (rawLine in frontmatter) {
            val line = rawLine.trimStart()
            if (line.isBlank()) continue
            if (line.startsWith("- ") && listKey == "tags") {
                tags += unquote(line.removePrefix("- ").trim())
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                listKey = null
                continue
            }
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when (key) {
                "name", "description", "when_to_use" -> {
                    fields[key] = unquote(value)
                    listKey = null
                }
                "tags" -> {
                    val parsed = parseTags(value)
                    tags += parsed
                    listKey = if (parsed.isEmpty()) "tags" else null
                }
                else -> listKey = null
            }
        }

        val fallbackName = sourcePath
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .ifBlank { "unnamed-skill" }
        val name = fields["name"]?.takeIf { it.isNotBlank() } ?: fallbackName
        return Skill(
            id = name,
            name = name,
            description = fields["description"].orEmpty(),
            whenToUse = fields["when_to_use"].orEmpty(),
            tags = tags.filter { it.isNotBlank() }.distinct(),
            sourcePath = sourcePath,
            body = body,
        )
    }

    private fun unquote(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length >= 2) {
            val first = trimmed.first()
            val last = trimmed.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return trimmed.substring(1, trimmed.length - 1)
            }
        }
        return trimmed
    }

    private fun parseTags(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        val cleaned = value.removePrefix("[").removeSuffix("]").trim()
        if (cleaned.isBlank()) return emptyList()
        val commaParts = cleaned.split(',').map { it.trim() }
        return commaParts
            .flatMap { part -> if (part.contains(' ')) part.split(Regex("\\s+")) else listOf(part) }
            .map(::unquote)
            .filter { it.isNotBlank() }
    }
}

class SkillCatalog(private val skills: List<Skill>) {

    fun all(): List<Skill> = skills

    fun search(query: String, limit: Int = 3): List<Skill> {
        val queryTokens = tokenize(query).distinct()
        if (queryTokens.isEmpty()) return skills.take(limit)
        return skills
            .map { skill -> skill to score(skill, queryTokens) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<Skill, Int>> { it.second }
                    .thenBy { it.first.name },
            )
            .take(limit)
            .map { it.first }
    }

    private fun score(skill: Skill, queryTokens: List<String>): Int {
        val nameTokens = tokenize(skill.name)
        val tagTokens = skill.tags.flatMap(::tokenize)
        val textTokens = tokenize("${skill.description} ${skill.whenToUse}")
        return queryTokens.sumOf { token ->
            var score = 0
            if (nameTokens.contains(token)) score += 5
            if (tagTokens.contains(token)) score += 4
            if (textTokens.contains(token)) score += 1
            score
        }
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotBlank() }
}
