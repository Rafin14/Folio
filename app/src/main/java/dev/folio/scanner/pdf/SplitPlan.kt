package dev.folio.scanner.pdf

/** Ordered, one-based groups. The export worker reads the same range grammar. */
internal data class SplitPlan(val groups: List<List<Int>>) {
    val pages = groups.flatten()
    val ends = groups.map { it.last() }.toSet()
    val ranges = groups.joinToString(", ") { group ->
        if (group.size == 1) group.first().toString() else "${group.first()}-${group.last()}"
    }

    /** Never sort, insert omitted pages, or join across a gap. */
    fun toggle(after: Int): SplitPlan {
        val index = groups.indexOfFirst { after in it }
        require(index >= 0)
        val group = groups[index]
        val next = groups.toMutableList()
        if (after == group.last()) {
            require(groups.getOrNull(index + 1)?.first() == after + 1)
            next[index] = group + next.removeAt(index + 1)
        } else {
            val left = after - group.first() + 1
            next[index] = group.take(left)
            next.add(index + 1, group.drop(left))
        }
        return SplitPlan(next)
    }

    companion object {
        fun every(count: Int, size: Int): SplitPlan {
            require(count in 1..500 && size in 1..count)
            return SplitPlan((1..count).toList().chunked(size))
        }

        fun parse(text: String, count: Int): SplitPlan {
            require(text.isNotBlank()) { "Enter pages or choose a shortcut." }
            require(text.length <= 5000 && text.count { it == ',' } < count) {
                "Choose at most $count groups."
            }
            require(text.split(',').none { it.isBlank() }) { "Enter a page after each comma." }
            return SplitPlan(splitGroups(text, count))
        }
    }
}
