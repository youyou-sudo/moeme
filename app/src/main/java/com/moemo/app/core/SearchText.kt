package com.moemo.app.core

/** Mirrors the search index built by the previous implementation: lowercase, space joined. */
fun buildSearchText(title: String, tags: List<String>): String =
    (listOf(title) + tags)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .lowercase()
