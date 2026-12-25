package com.alpsbte.pantograph.tiles.vector;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Reads a protocol buffers message, as vector tiles and glyphs are. Broken data throws an {@link IllegalArgumentException}. */
final class ProtobufReader {

	private final byte[] data;
	private int position;
	private final int end;
	/** Of the current field. */
	private int wireType;

	ProtobufReader(byte[] data) {
		this(data, 0, data.length);
	}

	private ProtobufReader(byte[] data, int start, int end) {
		this.data = data;
		this.position = start;
		this.end = end;
	}

	boolean hasMore() {
		return this.position < this.end;
	}

	/** Goes to the next field. @return its number */
	int nextField() {
		long tag = this.varint();
		this.wireType = (int) (tag & 7);
		return (int) (tag >>> 3);
	}

	long varint() {
		long value = 0;
		for (int shift = 0; shift < 64; shift += 7) {
			byte next = this.data[this.advance(1)];
			value |= (long) (next & 0x7F) << shift;
			if (next >= 0) {
				return value;
			}
		}
		throw new IllegalArgumentException("Varint too long");
	}

	static long zigZag(long value) {
		return (value >>> 1) ^ -(value & 1);
	}

	double fixed64AsDouble() {
		return ByteBuffer.wrap(this.data, this.advance(8), 8).order(ByteOrder.LITTLE_ENDIAN).getDouble();
	}

	float fixed32AsFloat() {
		return ByteBuffer.wrap(this.data, this.advance(4), 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
	}

	/** The field's bytes, as a message of its own. */
	ProtobufReader message() {
		int length = this.length();
		int start = this.advance(length);
		return new ProtobufReader(this.data, start, start + length);
	}

	byte[] bytes() {
		int length = this.length();
		int start = this.advance(length);
		return java.util.Arrays.copyOfRange(this.data, start, start + length);
	}

	String string() {
		int length = this.length();
		return new String(this.data, this.advance(length), length, StandardCharsets.UTF_8);
	}

	/** The varints of a packed field. */
	int[] packedInts() {
		ProtobufReader packed = this.message();
		int[] values = new int[packed.end - packed.position];
		int count = 0;
		while (packed.hasMore()) {
			values[count++] = (int) packed.varint();
		}
		return java.util.Arrays.copyOf(values, count);
	}

	/** Passes over the current field. */
	void skip() {
		switch (this.wireType) {
			case 0 -> this.varint();
			case 1 -> this.advance(8);
			case 2 -> this.advance(this.length());
			case 5 -> this.advance(4);
			default -> throw new IllegalArgumentException("Unknown wire type " + this.wireType);
		}
	}

	private int length() {
		long length = this.varint();
		if (length < 0 || length > this.end - this.position) {
			throw new IllegalArgumentException("Field longer than its message");
		}
		return (int) length;
	}

	/** @return where the bytes passed over start */
	private int advance(int count) {
		if (count > this.end - this.position) {
			throw new IllegalArgumentException("Message ends early");
		}
		int start = this.position;
		this.position += count;
		return start;
	}
}
