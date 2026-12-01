package com.aodcards

/** Pure card transformations shared by notification refreshes and regression tests. */
object CardGrouper {
    fun prepare(parsed: List<NotificationCard>, ongoingMode: Int, sortByTime: Boolean = false): List<NotificationCard> {
        val now = System.currentTimeMillis()
        val parsedCards = collapseSystemGroups(parsed, now)
        val permanent = parsedCards.filter { it.ongoing }
        val regular = parsedCards.filterNot { it.ongoing }
        val ongoingCards = when (ongoingMode) {
            0 -> permanent
            2 -> listOfNotNull(groupOngoing(permanent, now))
            else -> emptyList()
        }
        val rankedOrder = compareBy<NotificationCard> { it.systemRank }.thenByDescending { it.postTime }
        val order = if (sortByTime) compareByDescending<NotificationCard> { it.sortTime ?: it.postTime }.then(rankedOrder)
            else rankedOrder
        return (regular + ongoingCards).sortedWith(order)
    }

    fun collapseSystemGroups(cards: List<NotificationCard>, now: Long = System.currentTimeMillis()): List<NotificationCard> {
        val grouped = cards.filter { it.systemGroupKey != null }.groupBy { "${it.packageName}|${it.systemGroupKey}" }
        val handled = grouped.values.flatten().mapTo(hashSetOf()) { it.key }
        val result = cards.filterNot { it.key in handled }.toMutableList()
        grouped.values.forEach { group ->
            val summary = group.firstOrNull { it.isSystemGroupSummary }
            val children = group.filterNot { it.isSystemGroupSummary }
            if (summary == null && children.size > 1) {
                // Some apps publish a summary without visible text. Parsing may discard
                // that summary, but the children still carry a valid system group key.
                children.groupBy { it.ongoing }.values.forEach { members ->
                    val newest = withSenderImage(members)
                    val count = members.sumOf { it.groupCount.coerceAtLeast(1) }
                    result += if (members.size == 1) newest else newest.copy(
                        groupCount = count,
                        sortTime = groupSortTime(members, now),
                        reportedConversationCount = null,
                        systemRank = members.minOf { it.systemRank },
                        isCollapsedGroup = !newest.isConversation
                    )
                }
                return@forEach
            }
            if (summary != null && children.isNotEmpty()) {
                // Android's automatic summary can be ONGOING even when its children
                // are ordinary messages. The summary is a container, not a child.
                // Keep mixed groups separate so hiding ongoing items cannot hide messages.
                children.groupBy { it.ongoing }.values.forEach { members ->
                    val newest = withSenderImage(members)
                    val count = members.sumOf { it.groupCount.coerceAtLeast(1) }
                    result += newest.copy(
                        groupCount = count,
                        sortTime = groupSortTime(members, now),
                        reportedConversationCount = newest.reportedConversationCount.takeIf { members.size == 1 },
                        isCollapsedGroup = members.size > 1 && !newest.isConversation,
                        isSystemGroupSummary = false,
                        systemRank = minOf(summary.systemRank, members.minOf { it.systemRank })
                    )
                }
            } else {
                result += group.filterNot { it.isSystemGroupSummary }
                if (summary != null && children.isEmpty()) result += summary
            }
        }
        return result
    }

    private fun withSenderImage(members: List<NotificationCard>): NotificationCard {
        val newest = members.maxBy { it.postTime }
        if (newest.senderImage != null || newest.senderName.isNullOrBlank()) return newest
        val donor = members.asSequence()
            .filter { it.senderName == newest.senderName && it.senderImage != null }
            .maxByOrNull { it.postTime } ?: return newest
        return newest.copy(senderImage = donor.senderImage, hasCompositeAvatar = donor.hasCompositeAvatar)
    }

    private fun groupSortTime(members: List<NotificationCard>, now: Long): Long {
        val times = members.map { it.sortTime ?: it.postTime }
        // One UI uses the closest upcoming time, or the newest time already passed.
        return times.filter { it > now }.minOrNull() ?: times.max()
    }

    fun groupOngoing(cards: List<NotificationCard>, now: Long = System.currentTimeMillis()): NotificationCard? {
        if (cards.isEmpty()) return null
        val sorted = cards.sortedByDescending { it.postTime }
        val newest = sorted.first()
        fun detail(card: NotificationCard) = card.title.takeIf { it.isNotBlank() }
            ?: card.text.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: card.appName.takeIf { card.isCustomContent }
        val summaries = sorted.mapNotNull(::detail).distinct()
        return newest.copy(
            appName = "",
            senderName = null,
            conversationTitle = null,
            title = "",
            text = summaries.joinToString("\n"),
            ongoing = true,
            previewImage = null,
            senderImage = null,
            hasCompositeAvatar = false,
            groupCount = sorted.size,
            sortTime = groupSortTime(sorted, now),
            isOngoingGroup = true,
            systemRank = sorted.minOf { it.systemRank }
        )
    }


}

/** Honor app-defined groups and keep conversations distinct in system auto-groups. */
object NotificationGrouping {
    fun groupKey(isConversation: Boolean, shortcutId: String?, systemGroup: String?,
        isSystemGroup: Boolean, appGroup: String? = null): String? {
        if (!appGroup.isNullOrBlank()) return "app-group:$appGroup"
        if (isConversation) return shortcutId?.takeIf { it.isNotBlank() }?.let { "conversation:$it" }
        return systemGroup?.takeIf { isSystemGroup && it.isNotBlank() }
    }
}
