package com.say.terrariamobileserver

import com.say.terrariamobileserver.runtime.MonoServerBridgeAdapterTest
import com.say.terrariamobileserver.runtime.NativeServerEngineTest
import com.say.terrariamobileserver.worlds.WorldFileRulesTest
import org.junit.Test

/** Makes the existing dependency-free regression suites visible to Gradle's unit-test task. */
class LogicRegressionTest {
    @Test
    fun worldFileRules() = WorldFileRulesTest.runAll()

    @Test
    fun nativeEngineContract() = NativeServerEngineTest.runAll()

    @Test
    fun monoBridgeIsolation() = MonoServerBridgeAdapterTest.runAll()
}
