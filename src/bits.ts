// Bit-level writer/reader. Everything in the SMS payload is a single bit stream,
// so no field wastes padding bits. Values are plain JS numbers (safe up to 2^53).

export class BitWriter {
  private readonly bits: number[] = [];

  get length(): number {
    return this.bits.length;
  }

  writeBits(value: number, count: number): void {
    if (count === 0) {
      if (value !== 0) throw new RangeError(`value ${value} does not fit in 0 bits`);
      return;
    }
    if (!Number.isInteger(value) || value < 0 || value >= 2 ** count) {
      throw new RangeError(`value ${value} does not fit in ${count} bits`);
    }
    for (let i = count - 1; i >= 0; i--) {
      this.bits.push(Math.floor(value / 2 ** i) % 2);
    }
  }

  writeBool(value: boolean): void {
    this.bits.push(value ? 1 : 0);
  }

  /** Little-endian groups of `chunk` data bits, each followed by a continuation bit. */
  writeVarUint(value: number, chunk: number): void {
    if (!Number.isInteger(value) || value < 0) throw new RangeError(`bad varuint ${value}`);
    let rest = value;
    do {
      const data = rest % 2 ** chunk;
      rest = Math.floor(rest / 2 ** chunk);
      this.writeBits(data, chunk);
      this.writeBool(rest > 0);
    } while (rest > 0);
  }

  /**
   * Length-prefixed unsigned int: `lenBits` bits of bit-length, then the value
   * without its implicit leading 1. 0 -> just the length field (0).
   * Example with lenBits=5: 1 -> 5 bits, 60 -> 10 bits, 12000 -> 18 bits.
   */
  writeLenUint(value: number, lenBits: number): void {
    if (!Number.isInteger(value) || value < 0) throw new RangeError(`bad lenuint ${value}`);
    if (value === 0) {
      this.writeBits(0, lenBits);
      return;
    }
    const len = bitLength(value);
    if (len >= 2 ** lenBits) throw new RangeError(`value ${value} too large for lenuint(${lenBits})`);
    this.writeBits(len, lenBits);
    this.writeBits(value - 2 ** (len - 1), len - 1);
  }

  writeBytes(bytes: Uint8Array): void {
    for (const b of bytes) this.writeBits(b, 8);
  }

  writeAll(bits: readonly number[]): void {
    for (const b of bits) this.bits.push(b);
  }

  toBits(): number[] {
    return this.bits.slice();
  }
}

export class BitReader {
  private pos = 0;
  private readonly bits: readonly number[];

  constructor(bits: readonly number[]) {
    this.bits = bits;
  }

  get remaining(): number {
    return this.bits.length - this.pos;
  }

  get position(): number {
    return this.pos;
  }

  readBits(count: number): number {
    if (count > this.remaining) throw new RangeError('read past end of payload');
    let value = 0;
    for (let i = 0; i < count; i++) value = value * 2 + this.bits[this.pos++]!;
    return value;
  }

  readBool(): boolean {
    return this.readBits(1) === 1;
  }

  readVarUint(chunk: number): number {
    let value = 0;
    let shift = 0;
    for (;;) {
      value += this.readBits(chunk) * 2 ** shift;
      shift += chunk;
      if (!this.readBool()) return value;
      if (shift > 52) throw new RangeError('varuint too long');
    }
  }

  readLenUint(lenBits: number): number {
    const len = this.readBits(lenBits);
    if (len === 0) return 0;
    return 2 ** (len - 1) + this.readBits(len - 1);
  }

  readBytes(n: number): Uint8Array {
    const out = new Uint8Array(n);
    for (let i = 0; i < n; i++) out[i] = this.readBits(8);
    return out;
  }

  skip(count: number): void {
    if (count > this.remaining) throw new RangeError('skip past end of payload');
    this.pos += count;
  }

  slice(count: number): number[] {
    if (count > this.remaining) throw new RangeError('slice past end of payload');
    const out = this.bits.slice(this.pos, this.pos + count);
    this.pos += count;
    return out;
  }
}

export function bitLength(value: number): number {
  let len = 0;
  let v = value;
  while (v > 0) {
    len++;
    v = Math.floor(v / 2);
  }
  return len;
}

/** Pack bits into bytes (MSB first), zero-padding the last byte. */
export function bitsToBytes(bits: readonly number[]): Uint8Array {
  const out = new Uint8Array(Math.ceil(bits.length / 8));
  bits.forEach((b, i) => {
    if (b) out[i >> 3]! |= 0x80 >> (i & 7);
  });
  return out;
}

export function bytesToBits(bytes: Uint8Array): number[] {
  const out: number[] = [];
  for (const byte of bytes) for (let i = 7; i >= 0; i--) out.push((byte >> i) & 1);
  return out;
}
