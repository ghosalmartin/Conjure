package conjure

import androidx.compose.animation.core.LinearEasing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MotionTest {
    private val look = Look(mapOf(
        "motion" to mapOf(
            "quick" to mapOf("duration" to 120, "easing" to "linear"),
            "late" to mapOf("base" to "quick", "delay" to 50),
            "bouncy" to mapOf("spring" to mapOf("damping" to 0.4, "stiffness" to "low")),
            "rise" to mapOf("fade" to true, "slide" to "bottom", "distance" to 16, "duration" to 200),
        ),
        "easings" to mapOf("snap" to listOf(0.1, 0.9, 0.2, 1.0)),
    ))

    @Test
    fun `motion comes from the theme's tokens, specs, numbers and built in names`() {
        val quick = look.motion("quick")!!
        assertEquals(120, quick.duration)
        assertEquals(LinearEasing, quick.easing)
        val late = look.motion("late")!!
        assertEquals(120 to 50, late.duration to late.delay, "a token's base gives what it doesn't")
        val bouncy = look.motion("bouncy")!!
        assertTrue(bouncy.springy)
        assertEquals(0.4f, bouncy.damping)
        assertEquals(200f, bouncy.stiffness)
        assertEquals(450, look.motion(450)!!.duration)
        assertEquals(1500f, look.motion("snappy")!!.stiffness, "names the theme doesn't define are built in")
        assertEquals(300, look.motion(true)!!.duration)
        assertNull(look.motion(null))
        assertNull(look.motion("nowhere"))
        assertEquals(0, look.motion("quick", reduced = true)!!.duration, "reduced motion is instant")
    }

    @Test
    fun `easings are names, the theme's own, or cubic beziers`() {
        val own = look.easing("snap")
        val bezier = look.easing(listOf(0.1, 0.9, 0.2, 1.0))
        assertEquals(bezier.transform(0.3f), own.transform(0.3f))
        assertEquals(0.5f, look.easing("linear").transform(0.5f))
    }

    @Test
    fun `entrances come from shorthand, tokens and specs`() {
        val rise = look.entrance("rise", entering = true)!!
        assertEquals(0f, rise.fade)
        assertEquals("bottom", rise.edge)
        assertEquals(16f, rise.distance.amount)
        assertEquals(200, rise.motion.duration)

        val combo = look.entrance("fade+slideUp", entering = false)!!
        assertEquals("top", combo.edge, "an exit sliding up goes to the top")
        assertEquals(0f, combo.fade)
        assertEquals(100f, combo.distance.amount)
        assertTrue(combo.distance.percent)

        val spec = look.entrance(mapOf("scale" to 0.5, "stagger" to 40, "base" to "quick"), entering = true)!!
        assertEquals(0.5f, spec.scale)
        assertNull(spec.fade)
        assertEquals(40, spec.stagger)

        assertEquals(0f, look.entrance(mapOf("duration" to 90), true)!!.fade, "timing alone fades")
        val reduced = look.entrance("pop", true, reduced = true)!!
        assertNull(reduced.scale, "reduced motion only fades")
        assertNull(look.entrance(null, true))
    }

    @Test
    fun `children that go stay where they were while their exits play`() {
        fun child(id: String, exit: Any? = "fade") = mapOf("type" to "box", "id" to id, "exit" to exit)
        fun withLeaving(previous: List<Child>, current: List<Any?>) = withLeaving(previous, current) { look.exits(it, emptyList()) }
        val a = child("a")
        val b = child("b")
        val c = child("c", exit = null)
        val shown = withLeaving(emptyList(), listOf(a, b, c))
        assertEquals(listOf("a", "b", "c"), shown.map { it.key })

        val bGone = withLeaving(shown, listOf(a, c))
        assertEquals(listOf("a" to false, "b" to true, "c" to false), bGone.map { it.key to it.leaving })

        val cGone = withLeaving(withLeaving(shown, listOf(a, b)), listOf(a, b))
        assertEquals(listOf("a", "b"), cGone.map { it.key }, "without an exit, a child goes at once")

        val back = withLeaving(bGone, listOf(a, b, c))
        assertEquals(listOf("a" to false, "b" to false, "c" to false), back.map { it.key to it.leaving }, "one that comes back isn't going")

        val first = withLeaving(shown, listOf(b, c))
        assertEquals(listOf("a", "b", "c"), first.map { it.key })

        for (none in listOf(false, "nothing")) {
            val d = child("d", exit = none)
            val gone = withLeaving(withLeaving(emptyList(), listOf(a, d)), listOf(a))
            assertEquals(listOf("a"), gone.map { it.key }, "an exit of $none is none so it goes at once")
        }
        val themed = Look(mapOf("components" to mapOf("row box" to mapOf("exit" to "fade"))))
        assertTrue(themed.exits(mapOf("type" to "box", "id" to "e"), listOf(mapOf("type" to "row"))), "the theme can give an exit")
    }

    @Test
    fun `what a state gives moves from where it rests when there is no value of its own`() {
        assertEquals(1f, resting("scale"))
        assertEquals(1f, resting("scaleY"))
        assertEquals(1f, resting("alpha"))
        assertEquals(0f, resting("rotate"))
        val carried = mapOf(
            "pressed" to mapOf("scale" to 0.94, "if" to true),
            "hovered" to mapOf("scale" to 1.02, "background" to "raised"),
            "selected" to true,
            "animate" to "quick",
        )
        val given = stated(carried)
        assertEquals(setOf("scale", "background"), given.keys, "every state's values, held or not, without their conditions")
        assertEquals(0.94, given["scale"], "where two give one, the one put over the other wins, as when both hold")
    }

    @Test
    fun `scroll links hold at their ends`() {
        assertEquals(0f, between(-10f, 0f, 200f))
        assertEquals(0.5f, between(100f, 0f, 200f))
        assertEquals(1f, between(400f, 0f, 200f))
        assertEquals(1f, between(5f, 5f, 5f))
    }

    @Test
    fun `timelines are sorted steps of lengths`() {
        val steps = steps(listOf(
            mapOf("at" to 300, "values" to mapOf("scale" to 1.2)),
            mapOf("at" to 0, "values" to mapOf("translateX" to "50%", "alpha" to 0), "duration" to 100),
        ))
        assertEquals(listOf(0L, 300L), steps.map { it.at })
        assertTrue(steps[0].values.getValue("translateX").percent)
        assertEquals(100, steps[0].duration)
        assertEquals(300, steps[1].duration)
    }

    @Test
    fun `counting writes as many decimals as the number has`() {
        assertEquals(2, decimals("12.50"))
        assertEquals(0, decimals("12"))
        assertEquals("12.50", number(12.4999, 2))
        assertEquals("-0.5", number(-0.5, 1))
        assertEquals("42", number(41.6, 0))
        assertEquals("123456789", counting(123456789f, 123456789.0, "123456789"), "once there, the text exactly, not the float")
        assertEquals("50.0", counting(50f, 100.0, "100.0"), "on the way, the numbers between")
    }
}
