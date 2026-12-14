package com.redline.reprobe8.agent.tools

enum class ToolRisk {
    READ_ONLY,
    ACTIVE,
    DESTRUCTIVE,
}

enum class ToolAvailability {
    AVAILABLE,
    PLANNED,
}

data class ProbeToolSpec(
    val id: String,
    val title: String,
    val description: String,
    val risk: ToolRisk,
    val availability: ToolAvailability,
    val requiredPermissions: List<String>,
    val inputHint: String,
)

class ToolRegistry(private val tools: List<ProbeToolSpec>) {
    fun all(): List<ProbeToolSpec> = tools

    fun find(id: String): ProbeToolSpec? = tools.firstOrNull { it.id == id }
}
