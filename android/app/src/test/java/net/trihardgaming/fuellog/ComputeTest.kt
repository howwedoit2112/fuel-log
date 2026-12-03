package net.trihardgaming.fuellog

import net.trihardgaming.fuellog.data.Entry
import net.trihardgaming.fuellog.data.Repo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComputeTest {

    private fun e(
        id: Long,
        gallonsMilli: Long,
        mileage: Int,
        full: Boolean = true,
        reset: Boolean = false
    ) = Entry(
        id = id,
        truckId = 1L,
        truckNumber = "117",
        gallonsMilli = gallonsMilli,
        mileage = mileage,
        isFull = full,
        odometerReset = reset,
        note = null,
        loggedAt = id * 1000,
        createdAt = 0,
        updatedAt = null,
        edited = false,
        deletedAt = null
    )

    @Test
    fun firstFillHasNoMpgAndSecondFillComputesIt() {
        val c = Repo.compute(listOf(e(1, 100_000, 1_000), e(2, 50_000, 1_300)))
        assertNull(c[1L]!!.mpg)
        assertNull(c[1L]!!.deltaMiles)
        assertEquals(300, c[2L]!!.deltaMiles)
        assertEquals(300, c[2L]!!.intervalMiles)
        assertEquals(50_000L, c[2L]!!.intervalGallonsMilli)
        assertEquals(6.0, c[2L]!!.mpg!!, 0.0001)
    }

    @Test
    fun partialFillCarriesMilesAndGallonsIntoTheNextFullFill() {
        val c = Repo.compute(
            listOf(
                e(1, 100_000, 1_000),
                e(2, 20_000, 1_100, full = false),
                e(3, 40_000, 1_400)
            )
        )
        assertEquals(100, c[2L]!!.deltaMiles)
        assertNull(c[2L]!!.mpg)
        assertEquals(400, c[3L]!!.intervalMiles)
        assertEquals(60_000L, c[3L]!!.intervalGallonsMilli)
        assertEquals(400.0 / 60.0, c[3L]!!.mpg!!, 0.0001)
    }

    @Test
    fun odometerResetStartsANewSegmentWithNoNegativeMiles() {
        val c = Repo.compute(
            listOf(
                e(1, 100_000, 5_000),
                e(2, 100_000, 10, reset = true),
                e(3, 100_000, 310)
            )
        )
        assertNull(c[2L]!!.deltaMiles)
        assertEquals(300, c[3L]!!.deltaMiles)
        assertEquals(3.0, c[3L]!!.mpg!!, 0.0001)
    }

    @Test
    fun twoPartialsWithNoFullFillProduceNoMpgYet() {
        val c = Repo.compute(
            listOf(
                e(1, 100_000, 1_000),
                e(2, 20_000, 1_100, full = false),
                e(3, 20_000, 1_200, full = false)
            )
        )
        assertNull(c[3L]!!.mpg)
        assertEquals(100, c[3L]!!.deltaMiles)
    }
}
