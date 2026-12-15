package org.fox.ttrss;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.fox.ttrss.util.ProtobufWire;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * ProtobufWire の単体テスト。
 */
public class ProtobufWireTest {

	private static byte[] concat(byte[]... arrays) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] arr : arrays) {
			out.write(arr, 0, arr.length);
		}
		return out.toByteArray();
	}

	@Test
	public void decode_emptyInput_returnsEmptyList() {
		List<ProtobufWire.Field> fields = ProtobufWire.decode(new byte[0]);
		assertTrue(fields.isEmpty());
	}

	@Test
	public void encodeAndDecode_varintAndStringRoundTrip() {
		byte[] payload = concat(
				ProtobufWire.encodeVarintField(1, 0L),
				ProtobufWire.encodeVarintField(2, 127L),
				ProtobufWire.encodeVarintField(3, 128L),
				ProtobufWire.encodeVarintField(4, 16384L),
				ProtobufWire.encodeVarintField(5, Integer.MAX_VALUE),
				ProtobufWire.encodeVarintField(6, 1234567890123L),
				ProtobufWire.encodeStringField(7, "テスト文字列"),
				ProtobufWire.encodeBytesField(8, new byte[]{0x01, (byte) 0xFF, 0x00}));

		List<ProtobufWire.Field> fields = ProtobufWire.decode(payload);
		assertEquals(8, fields.size());
		assertEquals(Long.valueOf(0L), ProtobufWire.firstVarint(fields, 1));
		assertEquals(Long.valueOf(127L), ProtobufWire.firstVarint(fields, 2));
		assertEquals(Long.valueOf(128L), ProtobufWire.firstVarint(fields, 3));
		assertEquals(Long.valueOf(16384L), ProtobufWire.firstVarint(fields, 4));
		assertEquals(Long.valueOf(Integer.MAX_VALUE), ProtobufWire.firstVarint(fields, 5));
		assertEquals(Long.valueOf(1234567890123L), ProtobufWire.firstVarint(fields, 6));
		assertEquals("テスト文字列", ProtobufWire.firstString(fields, 7));

		List<byte[]> rawList = ProtobufWire.allBytes(fields, 8);
		assertEquals(1, rawList.size());
		byte[] rawCopy = rawList.get(0);
		assertArrayEquals(new byte[]{0x01, (byte) 0xFF, 0x00}, rawCopy);
		rawCopy[0] = 0x7F;
		assertEquals(0x01, ProtobufWire.allBytes(fields, 8).get(0)[0]);
		assertNull(ProtobufWire.firstVarint(fields, 7));
		assertEquals("", ProtobufWire.firstString(fields, 1));
	}

	@Test
	public void decode_mixedFixed32AndFixed64_parsesCorrectly() {
		// field 1 (fixed32) + field 2 (fixed64) + field 3 (varint)
		byte[] wire = new byte[]{
				(byte) ((1 << 3) | ProtobufWire.WIRE_FIXED32), 0x11, 0x22, 0x33, 0x44,
				(byte) ((2 << 3) | ProtobufWire.WIRE_FIXED64), 1, 2, 3, 4, 5, 6, 7, 8,
				(byte) ((3 << 3) | ProtobufWire.WIRE_VARINT), 0x2A
		};

		List<ProtobufWire.Field> fields = ProtobufWire.decode(wire);
		assertEquals(3, fields.size());
		assertEquals(ProtobufWire.WIRE_FIXED32, fields.get(0).getWireType());
		assertArrayEquals(new byte[]{0x11, 0x22, 0x33, 0x44}, fields.get(0).getBytesValue());
		assertEquals(ProtobufWire.WIRE_FIXED64, fields.get(1).getWireType());
		assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, fields.get(1).getBytesValue());
		assertEquals(Long.valueOf(42L), ProtobufWire.firstVarint(fields, 3));
		assertNull(fields.get(2).getBytesValue());
	}

	@Test
	public void nestedMessages_firstAndAllMessages_extractInOrder() {
		byte[] m1 = concat(ProtobufWire.encodeStringField(1, "alpha"), ProtobufWire.encodeVarintField(2, 100L));
		byte[] m2 = concat(ProtobufWire.encodeStringField(1, "beta"), ProtobufWire.encodeVarintField(2, 200L));
		byte[] invalidNested = new byte[]{(byte) ((1 << 3) | 3)};
		byte[] root = concat(
				ProtobufWire.encodeBytesField(5, m1),
				ProtobufWire.encodeBytesField(5, invalidNested),
				ProtobufWire.encodeBytesField(5, m2));

		List<ProtobufWire.Field> decoded = ProtobufWire.decode(root);
		List<ProtobufWire.Field> first = ProtobufWire.firstMessage(decoded, 5);
		assertNotNull(first);
		assertEquals("alpha", ProtobufWire.firstString(first, 1));
		assertEquals(Long.valueOf(100L), ProtobufWire.firstVarint(first, 2));

		List<List<ProtobufWire.Field>> all = ProtobufWire.allMessages(decoded, 5);
		assertEquals(2, all.size());
		assertEquals("alpha", ProtobufWire.firstString(all.get(0), 1));
		assertEquals("beta", ProtobufWire.firstString(all.get(1), 1));
	}

	@Test
	public void safetyLimits_exceedingBytesFieldsOrDepth_rejected() {
		byte[] small = ProtobufWire.encodeStringField(1, "hello");
		assertNull(ProtobufWire.decodeSafe(small, 10, 4));

		byte[] twoFields = concat(
				ProtobufWire.encodeVarintField(1, 1L),
				ProtobufWire.encodeVarintField(2, 2L));
		assertNull(ProtobufWire.decodeSafe(twoFields, 1, 1024));

		// ネスト深度上限（16）確認
		byte[] nested = ProtobufWire.encodeStringField(1, "leaf");
		List<ProtobufWire.Field> rootFields = ProtobufWire.decode(ProtobufWire.encodeBytesField(1, nested));
		assertNotNull(ProtobufWire.firstMessage(rootFields, 1, ProtobufWire.DEFAULT_MAX_DEPTH - 1));
		assertNull(ProtobufWire.firstMessage(rootFields, 1, ProtobufWire.DEFAULT_MAX_DEPTH));
		assertTrue(ProtobufWire.allMessages(rootFields, 1, ProtobufWire.DEFAULT_MAX_DEPTH).isEmpty());
	}

	@Test
	public void malformedInputs_rejectedByDecodeAndDecodeSafe() {
		byte[][] invalidInputs = new byte[][]{
				// 10 バイト超過 varint
				new byte[]{0x08, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
						(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01},
				// 64-bit オーバーフロー varint（10 バイト目に上位ビットあり）
				new byte[]{0x08, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
						(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x02},
				// varint 切り詰め
				new byte[]{0x08, (byte) 0x80},
				// fixed32 切り詰め
				new byte[]{(byte) ((1 << 3) | ProtobufWire.WIRE_FIXED32), 0x01, 0x02, 0x03},
				// fixed64 切り詰め
				new byte[]{(byte) ((1 << 3) | ProtobufWire.WIRE_FIXED64), 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07},
				// length-delimited 境界超過
				new byte[]{(byte) ((1 << 3) | ProtobufWire.WIRE_LENGTH_DELIMITED), 0x05, 0x61, 0x62},
				// 非対応ワイヤタイプ (3, 4, 6, 7)
				new byte[]{(byte) ((1 << 3) | 3)},
				new byte[]{(byte) ((1 << 3) | 4)},
				new byte[]{(byte) ((1 << 3) | 6)},
				new byte[]{(byte) ((1 << 3) | 7)},
				// フィールド番号 0 の不正タグ
				new byte[]{0x00, 0x01}
		};

		for (byte[] invalid : invalidInputs) {
			assertNull(ProtobufWire.decodeSafe(invalid));
			try {
				ProtobufWire.decode(invalid);
				fail("Expected IllegalArgumentException");
			} catch (IllegalArgumentException expected) {
				// 期待通り
			}
		}

		assertNull(ProtobufWire.decodeSafe(null));
		assertNull(ProtobufWire.decodeSafe(new byte[0], -1, 100));
		assertNull(ProtobufWire.decodeSafe(new byte[0], 100, -1));
		try {
			ProtobufWire.encodeVarint(-1L);
			fail("Expected IllegalArgumentException for negative varint");
		} catch (IllegalArgumentException expected) {
			// 期待通り
		}
	}
}
