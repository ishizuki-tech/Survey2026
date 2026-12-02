package com.negi.survey

/** Selects existing fixtures in their original order; absent arguments preserve the full default. */
fun <T> selectFixtures(
    fixtures: List<T>, fixtureIds: String?, nodeIds: String?,
    fixtureId: (T) -> String, nodeId: (T) -> String,
): List<T> {
    require(fixtureIds == null || nodeIds == null) { "Specify FIXTURE_IDS or NODE_IDS, not both" }
    if (fixtureIds == null && nodeIds == null) return fixtures
    val tokens = (fixtureIds ?: nodeIds!!).split(',').map(String::trim)
    require(tokens.all(String::isNotEmpty)) { "Fixture selection must not be empty" }
    val requested = tokens.toSet()
    val key = if (fixtureIds != null) fixtureId else nodeId
    val unknown = requested - fixtures.map(key).toSet()
    require(unknown.isEmpty()) { "Unknown fixture selection: $unknown" }
    return fixtures.filter { key(it) in requested }
}
