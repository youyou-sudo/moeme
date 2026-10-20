package com.moemo.app.media.ocr

/**
 * Reads the character dictionary out of the recognition model's `inference.yml`.
 *
 * The file produced by PaddleOCR is not a general YAML document, so this only walks the indented
 * `PostProcess.character_dict` list the same way the reference Android SDK does. A character that
 * the model can emit but that is missing from the list would decode to nothing, so the trailing
 * space is appended when the export omitted it.
 */
object RecDictionary {

    fun parse(yaml: String): List<String> {
        val lines = yaml.replace("\r\n", "\n").replace('\r', '\n').split('\n')

        val postProcessLine = lines.indexOfFirst { it.trim() == "PostProcess:" }
        require(postProcessLine >= 0) { "missing PostProcess in recognition config" }
        val postProcessIndent = leadingSpaces(lines[postProcessLine])

        val characterDictLine = findCharacterDictLine(lines, postProcessLine + 1, postProcessIndent)
        require(characterDictLine >= 0) { "missing character_dict in recognition config" }
        val characterDictIndent = leadingSpaces(lines[characterDictLine])

        val characters = mutableListOf<String>()
        var index = characterDictLine + 1
        while (index < lines.size) {
            val line = lines[index]
            val indent = leadingSpaces(line)
            val content = line.substring(indent)
            val trimmed = content.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                index++
                continue
            }
            if (!content.startsWith("-")) {
                if (indent <= characterDictIndent) break
                index++
                continue
            }
            characters += parseScalar(content.substring(1))
            index++
        }

        require(characters.isNotEmpty()) { "empty character_dict in recognition config" }
        if (characters.lastOrNull() != " ") characters += " "
        return characters
    }

    private fun findCharacterDictLine(lines: List<String>, start: Int, postProcessIndent: Int): Int {
        var index = start
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                index++
                continue
            }
            val indent = leadingSpaces(line)
            if (indent <= postProcessIndent) break
            if (trimmed == "character_dict:") return index
            index++
        }
        return -1
    }

    private fun leadingSpaces(line: String): Int {
        var count = 0
        while (count < line.length && line[count] == ' ') count++
        return count
    }

    private fun parseScalar(raw: String): String {
        val value = raw.dropWhile { it == ' ' }
        if (value.length >= 2 && value.first() == '\'' && value.last() == '\'') {
            return value.substring(1, value.length - 1).replace("''", "'")
        }
        if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
            return value.substring(1, value.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
        }
        return value
    }
}
