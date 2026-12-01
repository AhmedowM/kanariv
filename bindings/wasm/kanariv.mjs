/**
 * Unified ESM wrapper over both the C++ (`createKanarivCppModule`) and Rust
 * (`createKanarivRustModule`) WebAssembly builds of kanariv.
 */
export class KanarivClient {
  /** @param {any} mod @param {'cpp'|'rust'} backend @param {string|null} idbfsMount */
  constructor(mod, backend, idbfsMount = null) {
    this.mod = mod;
    this.backend = backend;
    this.idbfsMount = idbfsMount;
  }

  /**
   * Instantiate a kanariv WASM module and initialize its in-process engine/daemon.
   * @param {(opts?: any) => Promise<any>} factory
   * @param {{ backend?: 'cpp'|'rust', dbPath?: string, idbfsMount?: string|null, moduleOptions?: any }} [opts]
   */
  static async create(factory, opts = {}) {
    const backend = opts.backend ?? 'cpp';
    const dbPath = opts.dbPath ?? ':memory:';
    const idbfsMount = opts.idbfsMount ?? null;
    const mod = await factory(opts.moduleOptions ?? {});

    if (idbfsMount && mod.FS && mod.IDBFS) {
      try {
        mod.FS.mkdir(idbfsMount);
      } catch {
        // Directory may already exist.
      }
      mod.FS.mount(mod.IDBFS, {}, idbfsMount);
      await new Promise((resolve, reject) => {
        mod.FS.syncfs(true, (err) => (err ? reject(err) : resolve()));
      });
    }

    const rc = mod.ccall('kanariv_wasm_init', 'number', ['string'], [dbPath]);
    if (rc !== 0) {
      throw new Error(`kanariv_wasm_init(${dbPath}) failed with code ${rc}`);
    }
    return new KanarivClient(mod, backend, idbfsMount);
  }

  /** @returns {Record<string, any>} */
  buildInfo() {
    const fn = this.backend === 'rust' ? 'kanariv_wasm_build_info_json' : 'kanariv_build_info_json';
    return JSON.parse(this.mod.ccall(fn, 'string', [], []));
  }

  /** @returns {Record<string, any>} */
  status() {
    return JSON.parse(this.mod.ccall('kanariv_wasm_status_json', 'string', [], []));
  }

  /** @param {Record<string, any>} cmd @returns {Record<string, any>} */
  dispatch(cmd) {
    const json = this.mod.ccall('kanariv_wasm_dispatch_json', 'string', ['string'], [JSON.stringify(cmd)]);
    return JSON.parse(json);
  }

  /**
   * Probe an in-memory audio buffer (C++ WASM).
   * @param {Uint8Array} bytes
   * @param {string} [name]
   */
  probeMemory(bytes, name = 'memory') {
    const ptr = this.mod._malloc(bytes.length);
    try {
      this.mod.HEAPU8.set(bytes, ptr);
      const json = this.mod.ccall(
        'kanariv_wasm_probe_memory',
        'string',
        ['number', 'number', 'string'],
        [ptr, bytes.length, name],
      );
      return JSON.parse(json);
    } finally {
      this.mod._free(ptr);
    }
  }

  /**
   * Advance one synchronous decode-pump + monitor tick (single-threaded WASM).
   * @returns {number} 0 on success.
   */
  tick() {
    return this.mod.ccall('kanariv_wasm_tick', 'number', [], []);
  }

  /**
   * Register an in-memory audio buffer for playback via Engine's SourceResolver.
   * @param {Uint8Array} bytes
   * @param {string} key
   * @param {string} [title]
   */
  registerMemoryTrack(bytes, key, title = key) {
    const ptr = this.mod._malloc(bytes.length);
    try {
      this.mod.HEAPU8.set(bytes, ptr);
      if (this.backend === 'rust') {
        const rc = this.mod.ccall(
          'kanariv_wasm_register_memory_source',
          'number',
          ['number', 'number', 'string'],
          [ptr, bytes.length, key],
        );
        return { ok: rc === 0, rc };
      }
      const json = this.mod.ccall(
        'kanariv_wasm_register_memory_track',
        'string',
        ['number', 'number', 'string', 'string'],
        [ptr, bytes.length, key, title],
      );
      return JSON.parse(json);
    } finally {
      this.mod._free(ptr);
    }
  }

  /** Persist mounted IDBFS state to IndexedDB. */
  async syncFs() {
    if (!this.idbfsMount || !this.mod.FS) return;
    await new Promise((resolve, reject) => {
      this.mod.FS.syncfs(false, (err) => (err ? reject(err) : resolve()));
    });
  }

  /** Shut down the in-process engine/daemon and flush IDBFS if mounted. */
  async shutdown() {
    this.mod.ccall('kanariv_wasm_shutdown', null, [], []);
    await this.syncFs();
  }
}
