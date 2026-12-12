package com.aifusion.scanner.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class VisionModuleRouterTest {
    private class FakeModule(
        override val capability: VisionCapability,
        override val priority: Int
    ) : VisionModule {
        override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
            callback(Result.success(VisionModuleOutput()))
        }
    }

    @Test
    fun resolvesHighestPriorityModuleForCapability() {
        val fallback = FakeModule(VisionCapability.OBJECT_DETECTION, 10)
        val accelerated = FakeModule(VisionCapability.OBJECT_DETECTION, 100)
        val router = VisionModuleRouter(listOf(fallback, accelerated))

        assertSame(accelerated, router.resolve(VisionCapability.OBJECT_DETECTION))
    }

    @Test
    fun providersAreOrderedByPriorityForFallback() {
        val fallback = FakeModule(VisionCapability.OBJECT_DETECTION, 10)
        val preferred = FakeModule(VisionCapability.OBJECT_DETECTION, 50)
        val router = VisionModuleRouter(listOf(fallback, preferred))

        assertEquals(listOf(preferred, fallback), router.resolveAll(VisionCapability.OBJECT_DETECTION))
    }

    @Test
    fun reportsMissingCapabilityAsNull() {
        val router = VisionModuleRouter()
        assertEquals(null, router.resolve(VisionCapability.SEGMENTATION))
    }
}
