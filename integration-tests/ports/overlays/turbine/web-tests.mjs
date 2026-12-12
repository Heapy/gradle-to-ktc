// Mocha loads this file after installing its test globals. Kotlin/JS registers
// tests on import. The WasmJS entry point exports a separate initializer.
if (process.env.TURBINE_RUNTIME === 'wasmJs') {
  globalThis.kotlinTest = {}
  const { startUnitTests } = await import('./build/tasks/_turbine_buildWasmJsAppWasmJsTestDebug/turbine_test.mjs')
  startUnitTests()
} else if (process.env.TURBINE_RUNTIME === 'js') {
  await import('./build/artifacts/CompiledWebArtifact/turbinejsTestrelease/kotlin-output/turbine_test.mjs')
} else {
  throw new Error('Set TURBINE_RUNTIME to js or wasmJs')
}
