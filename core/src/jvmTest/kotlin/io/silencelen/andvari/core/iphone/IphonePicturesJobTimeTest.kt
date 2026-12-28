package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The pictures job of the iPhone UI tests runs the pages shown as sheets and every class of part 0. A step that is cut at its limit
 * leaves out the tests whose turn hadn't come, and a job that is cut at its limit keeps no results. So the limits have room for the
 * longest that these tests can take, counted from their own files. GitHub reads the workflow, never this build, so it is read here
 * as text.
 */
class IphonePicturesJobTimeTest {
    private val root = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..")

    /** The lines of the pictures job, without its comments. */
    private val job: List<String> by lazy {
        val all = File(root, ".github/workflows/ios-uitest.yml").readLines()
        val at = all.indexOf("  pictures:")
        assertTrue(at >= 0, "the workflow has the job pictures")
        all.drop(at + 1).takeWhile { !Regex(" {2}[a-z][a-z0-9-]*:").matches(it) }.filter { !it.trimStart().startsWith("#") }
    }

    /** The lines of the job's step with the id [id]. */
    private fun step(id: String): List<String> {
        val at = job.indexOf("        id: $id")
        assertTrue(at >= 0, "the job has the step $id")
        return job.drop(at).takeWhile { !it.startsWith("      - ") }
    }

    private fun List<String>.number(pattern: String): Int {
        val found = mapNotNull { Regex(pattern).find(it)?.groupValues?.get(1)?.toInt() }
        assertEquals(1, found.size, "one line like $pattern")
        return found.single()
    }

    private fun limitOf(id: String): Int = step(id).number("^ {8}timeout-minutes: (\\d+)$")

    /** The lock checks of the pages shown as sheets, which have a step of their own. */
    private val lockChecks: List<String> by lazy {
        job.dropWhile { it.trim() != "UITEST_LOCK_CHECKS: >-" }.drop(1).map { it.trim() }.takeWhile { it.startsWith("test") }
    }

    private val partZero: List<String> by lazy {
        File(root, "app-ios/uitest/parts.txt").readLines().filter { it.startsWith("0 ") }.map { it.removePrefix("0 ").trim() }
    }

    /** The longest that the tests of [name] can take in the step [id], in minutes. Each is cut at its own allowance, else at its class's, else at the step's. */
    private fun longest(name: String, id: String, chosen: (String) -> Boolean = { true }): Int {
        val swift = File(root, "app-ios/AndvariUITests/Tests/$name.swift").readText()
        val names = Regex("func (test\\w+)\\(").findAll(swift).map { it.groupValues[1] }.toList()
        val bodies = Regex("\n {4}func (test\\w+)\\(.*?\n {4}}", RegexOption.DOT_MATCHES_ALL).findAll(swift).associate { it.groupValues[1] to it.value }
        assertEquals(names, bodies.keys.toList(), "every test of $name is found, from its start to its end")
        val tests = names.filter(chosen)
        assertTrue(tests.isNotEmpty(), "$name has tests")
        // An allowance set outside the tests counts for every test of the class that sets none of its own.
        val forAll = allowance(name, bodies.values.fold(swift) { rest, body -> rest.replace(body, "") })
            ?: step(id).number("-default-test-execution-time-allowance (\\d+)")
        return tests.sumOf { ((allowance(name, bodies.getValue(it)) ?: forAll) + 59) / 60 }
    }

    /** The longest allowance that [swift], a part of the class [name], sets, in seconds; null where it sets none. */
    private fun allowance(name: String, swift: String): Int? =
        Regex("executionTimeAllowance *([-+*/]?=.*)").findAll(swift).map { it.groupValues[1].trim() }
            .maxOfOrNull { Regex("= (\\d+)").matchEntire(it)?.groupValues?.get(1)?.toInt() ?: error("$name sets an allowance that isn't a number: $it") }

    @Test
    fun theStepOfThePagesAndPartZeroHasTimeForEveryTest() {
        assertTrue(partZero.isNotEmpty(), "part 0 has classes")
        val tests = longest(SHEETS, "sheets") { it !in lockChecks } + partZero.sumOf { longest(it, "sheets") }
        val limit = limitOf("sheets")
        assertTrue(tests + STARTS <= limit, "the step has $limit minutes; its tests can take $tests, and the runner's starts $STARTS more")
    }

    @Test
    fun theStepOfTheLockChecksHasTimeForEveryTest() {
        assertEquals(3, lockChecks.size, "the lock checks: $lockChecks")
        val tests = longest(SHEETS, "locks") { it in lockChecks }
        val limit = limitOf("locks")
        assertTrue(tests + STARTS <= limit, "the step has $limit minutes; its tests can take $tests, and the runner's starts $STARTS more")
    }

    @Test
    fun theJobHasTimeForItsStepsAndToKeepTheResults() {
        val steps = BUILD + limitOf("locks") + limitOf("sheets") + KEEP
        val limit = job.number("^ {4}timeout-minutes: .* \\|\\| (\\d+) }}$")
        assertTrue(steps <= limit, "the job has $limit minutes; its steps can take $steps")
        assertTrue(limit < 360, "GitHub ends a job after 360 minutes")
    }

    private companion object {
        const val SHEETS = "SheetPagesTests"

        /** Minutes for the test runner's start, and for its start again after a test that was cut. */
        const val STARTS = 10

        /** Minutes for the job's steps before its tests, and for the ones that keep the results. */
        const val BUILD = 20
        const val KEEP = 5
    }
}
