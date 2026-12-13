package com.cyber6.client

/**
 * Cyber6 v1.1 — per-process gomobile runtime loading for the
 * engine processes (`:xray`, `:masque`). See core/MASQUE.md §5
 * for the full analysis; the short version:
 *
 * The APK's single dex holds ONE copy of gomobile's `go.*`
 * support classes (libbox's), whose `go.Seq` static init loads
 * "box" and binds Seq's natives to the libbox runtime. An engine
 * process must therefore, BEFORE touching its engine's classes:
 *
 *  1. force `go.Seq` to initialise (spending its one
 *     loadLibrary("box") + Seq.init against libbox), then
 *  2. load its own engine .so, whose name-bound
 *     `Java_…` exports the JVM then resolves lazily.
 *
 * v1.3.2 correction (core/XRAY.md §13): the original
 * step-2 claim — that the engine .so's JNI_OnLoad
 * RE-REGISTERS `go.Seq`'s natives against the engine
 * runtime — is FALSE for libgojni.so: it exports no
 * JNI_OnLoad at all, and its Seq support's cached
 * Java method IDs are populated only by its own
 * `Java_go_Seq_init`, which never runs here (step 1
 * consumed `go.Seq.init()` for libbox). Consequence:
 * in an engine process, PLAIN bound calls (String
 * in/out — LibXray.invoke, masquelib's fetch calls)
 * work, but any call that hands a Java OBJECT to Go
 * (a Seq-PROXY conversion: registerDialerController,
 * setProtector) dereferences NULL cached IDs and
 * crashes natively. Engine processes must therefore
 * NEVER hand Java objects to their engine runtime —
 * both engines now live by that rule (MASQUE since
 * v1.1.3, Xray since v1.3.2).
 *
 * The other engines' classes are never touched in an engine
 * process, and the main process never loads an engine .so.
 * Idempotent; safe to call from every service in the process.
 * Throws the linkage error to the caller, which surfaces it as
 * the connection error (never a silent hang).
 */
object EngineProcess {

    @Volatile private var xrayLoaded = false
    @Volatile private var masqueLoaded = false

    private fun forceSharedSeqInit() {
        // Initialises go.Seq (libbox's copy): loads libbox.so and
        // runs its static Seq.init(). Deliberately the FIRST
        // gomobile touch in an engine process.
        Class.forName("go.Seq")
    }

    /** Prepare this process to use libXray (the `:xray` process). */
    @Synchronized
    fun loadXrayRuntime() {
        if (xrayLoaded) return
        forceSharedSeqInit()
        System.loadLibrary("gojni")
        xrayLoaded = true
    }

    /** Prepare this process to use masquelib (the `:masque` process). */
    @Synchronized
    fun loadMasqueRuntime() {
        if (masqueLoaded) return
        forceSharedSeqInit()
        System.loadLibrary("masque")
        masqueLoaded = true
    }
}
