export type KanarivBackend = 'cpp' | 'rust';

export interface KanarivCreateOptions {
  backend?: KanarivBackend;
  dbPath?: string;
  idbfsMount?: string | null;
  moduleOptions?: Record<string, unknown>;
}

export class KanarivClient {
  readonly mod: unknown;
  readonly backend: KanarivBackend;
  readonly idbfsMount: string | null;

  static create(
    factory: (opts?: Record<string, unknown>) => Promise<unknown>,
    opts?: KanarivCreateOptions,
  ): Promise<KanarivClient>;

  buildInfo(): Record<string, unknown>;
  status(): Record<string, unknown>;
  dispatch(cmd: Record<string, unknown>): Record<string, unknown>;
  probeMemory(bytes: Uint8Array, name?: string): Record<string, unknown>;
  tick(): number;
  registerMemoryTrack(bytes: Uint8Array, key: string, title?: string): Record<string, unknown>;
  syncFs(): Promise<void>;
  shutdown(): Promise<void>;
}
