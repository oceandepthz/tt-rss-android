package org.fox.ttrss.util;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 外部依存なしの軽量・安全な Protobuf Wire Format リーダー／エンコーダ（Issue #29 / #30 共用）。
 *
 * <p>信頼境界外のバイナリ入力に対してサイズ上限・フィールド数上限・ネスト深度上限・
 * 10 バイト超過 varint・非推奨ワイヤタイプ・境界超過の検証を行い、安全に解析する。
 */
public final class ProtobufWire {
	public static final int WIRE_VARINT = 0;
	public static final int WIRE_FIXED64 = 1;
	public static final int WIRE_LENGTH_DELIMITED = 2;
	public static final int WIRE_FIXED32 = 5;

	public static final int DEFAULT_MAX_BYTES = 4 * 1024 * 1024;
	public static final int DEFAULT_MAX_FIELDS = 10000;
	public static final int DEFAULT_MAX_DEPTH = 16;

	private static final int MAX_FIELD_NUMBER = 0x1FFFFFFF;

	/**
	 * デコード済みの単一 Protobuf フィールドを保持する不変クラス。
	 */
	public static final class Field {
		private final int fieldNumber;
		private final int wireType;
		private final long varintValue;
		private final byte[] bytesValue;

		private Field(int fieldNumber, int wireType, long varintValue, byte[] bytesValue) {
			this.fieldNumber = fieldNumber;
			this.wireType = wireType;
			this.varintValue = varintValue;
			this.bytesValue = bytesValue;
		}

		public int getFieldNumber() {
			return fieldNumber;
		}

		public int getWireType() {
			return wireType;
		}

		public long getVarintValue() {
			return varintValue;
		}

		/**
		 * バイト列値を防御コピーして返す（{@link #WIRE_VARINT} の場合は {@code null}）。
		 */
		public byte[] getBytesValue() {
			return bytesValue == null ? null : Arrays.copyOf(bytesValue, bytesValue.length);
		}

		/**
		 * バイト列値を UTF-8 文字列として返す（非バイト型の場合は空文字列）。
		 */
		public String getStringValue() {
			return bytesValue == null ? "" : new String(bytesValue, StandardCharsets.UTF_8);
		}
	}

	private ProtobufWire() {
	}

	/**
	 * Protobuf バイナリをデフォルト制限値でフィールド列へデコードする。
	 *
	 * @param bytes 入力バイナリ
	 * @return フィールド列（変更不可リスト）
	 * @throws IllegalArgumentException 不正な Protobuf 入力または制限超過時
	 */
	public static List<Field> decode(byte[] bytes) {
		return decode(bytes, DEFAULT_MAX_FIELDS, DEFAULT_MAX_BYTES);
	}

	/**
	 * Protobuf バイナリをフィールド列へデコードする。不正入力時は {@link IllegalArgumentException} を送出する。
	 *
	 * @param bytes 入力バイナリ
	 * @param maxFields 許容最大フィールド数（0 以上）
	 * @param maxBytes 許容最大バイト数（0 以上）
	 * @return フィールド列（変更不可リスト）
	 * @throws IllegalArgumentException 不正な Protobuf 入力または制限超過時
	 */
	public static List<Field> decode(byte[] bytes, int maxFields, int maxBytes) {
		if (bytes == null) {
			throw new IllegalArgumentException("入力バイト列が null です");
		}
		if (maxFields < 0 || maxBytes < 0) {
			throw new IllegalArgumentException("制限値は 0 以上を指定してください");
		}

		int totalLen = bytes.length;
		if (totalLen > maxBytes) {
			throw new IllegalArgumentException("入力サイズが上限を超過しています");
		}

		int[] posRef = new int[]{0};
		List<Field> fields = new ArrayList<>();
		int count = 0;

		while (posRef[0] < totalLen) {
			count++;
			if (count > maxFields) {
				throw new IllegalArgumentException("フィールド数が上限を超過しています");
			}

			long tag = readVarint(bytes, posRef, totalLen);
			long rawFieldNumber = tag >>> 3;
			int wireType = (int) (tag & 0x07L);

			if (tag < 0L || rawFieldNumber <= 0L || rawFieldNumber > MAX_FIELD_NUMBER) {
				throw new IllegalArgumentException("不正なフィールドタグです");
			}
			int fieldNumber = (int) rawFieldNumber;

			if (wireType == WIRE_VARINT) {
				long val = readVarint(bytes, posRef, totalLen);
				fields.add(new Field(fieldNumber, wireType, val, null));
			} else if (wireType == WIRE_FIXED64) {
				int pos = posRef[0];
				if (pos + 8 > totalLen) {
					throw new IllegalArgumentException("fixed64 の途中でデータが終わっています");
				}
				byte[] val = Arrays.copyOfRange(bytes, pos, pos + 8);
				posRef[0] = pos + 8;
				fields.add(new Field(fieldNumber, wireType, 0L, val));
			} else if (wireType == WIRE_LENGTH_DELIMITED) {
				long len = readVarint(bytes, posRef, totalLen);
				int pos = posRef[0];
				if (len < 0L || len > (long) (totalLen - pos)) {
					throw new IllegalArgumentException("length-delimited フィールド長が不正です");
				}
				int intLen = (int) len;
				byte[] val = intLen == 0 ? new byte[0] : Arrays.copyOfRange(bytes, pos, pos + intLen);
				posRef[0] = pos + intLen;
				fields.add(new Field(fieldNumber, wireType, 0L, val));
			} else if (wireType == WIRE_FIXED32) {
				int pos = posRef[0];
				if (pos + 4 > totalLen) {
					throw new IllegalArgumentException("fixed32 の途中でデータが終わっています");
				}
				byte[] val = Arrays.copyOfRange(bytes, pos, pos + 4);
				posRef[0] = pos + 4;
				fields.add(new Field(fieldNumber, wireType, 0L, val));
			} else {
				throw new IllegalArgumentException("未対応または非推奨のワイヤタイプです: " + wireType);
			}
		}

		return Collections.unmodifiableList(fields);
	}

	/**
	 * 不正入力時に例外を投げず {@code null} を返す安全版デコーダ（デフォルト制限値）。
	 */
	public static List<Field> decodeSafe(byte[] bytes) {
		return decodeSafe(bytes, DEFAULT_MAX_FIELDS, DEFAULT_MAX_BYTES);
	}

	/**
	 * 不正入力時に例外を投げず {@code null} を返す安全版デコーダ。
	 */
	public static List<Field> decodeSafe(byte[] bytes, int maxFields, int maxBytes) {
		try {
			return decode(bytes, maxFields, maxBytes);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/**
	 * 指定フィールド番号の最初の varint 値を返す（該当なし・型違い時は {@code null}）。
	 */
	public static Long firstVarint(List<Field> fields, int fieldNumber) {
		if (fields == null) {
			return null;
		}
		for (Field entry : fields) {
			if (entry.getFieldNumber() == fieldNumber && entry.getWireType() == WIRE_VARINT) {
				return Long.valueOf(entry.getVarintValue());
			}
		}
		return null;
	}

	/**
	 * 指定フィールド番号の最初の length-delimited 文字列を返す（該当なし時は空文字）。
	 */
	public static String firstString(List<Field> fields, int fieldNumber) {
		if (fields == null) {
			return "";
		}
		for (Field entry : fields) {
			if (entry.getFieldNumber() == fieldNumber && entry.getWireType() == WIRE_LENGTH_DELIMITED) {
				return entry.getStringValue();
			}
		}
		return "";
	}

	/**
	 * 指定フィールド番号の全 length-delimited バイト列を順序通りに返す。
	 */
	public static List<byte[]> allBytes(List<Field> fields, int fieldNumber) {
		if (fields == null) {
			return Collections.emptyList();
		}
		List<byte[]> out = new ArrayList<>();
		for (Field entry : fields) {
			if (entry.getFieldNumber() == fieldNumber && entry.getWireType() == WIRE_LENGTH_DELIMITED) {
				byte[] copy = entry.getBytesValue();
				if (copy != null) {
					out.add(copy);
				}
			}
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * 指定フィールド番号の最初の埋め込みメッセージをデコードして返す（深度 0 開始）。
	 */
	public static List<Field> firstMessage(List<Field> fields, int fieldNumber) {
		return firstMessage(fields, fieldNumber, 0);
	}

	/**
	 * 指定フィールド番号の最初の埋め込みメッセージをデコードして返す（深度超過・不正時は {@code null}）。
	 */
	public static List<Field> firstMessage(List<Field> fields, int fieldNumber, int depth) {
		if (fields == null || depth < 0 || depth >= DEFAULT_MAX_DEPTH) {
			return null;
		}
		for (Field entry : fields) {
			if (entry.getFieldNumber() == fieldNumber && entry.getWireType() == WIRE_LENGTH_DELIMITED) {
				return decodeSafe(entry.bytesValue);
			}
		}
		return null;
	}

	/**
	 * 指定フィールド番号の全埋め込みメッセージをデコードして返す（深度 0 開始）。
	 */
	public static List<List<Field>> allMessages(List<Field> fields, int fieldNumber) {
		return allMessages(fields, fieldNumber, 0);
	}

	/**
	 * 指定フィールド番号の全埋め込みメッセージをデコードして返す（深度超過時は空リスト）。
	 */
	public static List<List<Field>> allMessages(List<Field> fields, int fieldNumber, int depth) {
		if (fields == null || depth < 0 || depth >= DEFAULT_MAX_DEPTH) {
			return Collections.emptyList();
		}
		List<List<Field>> out = new ArrayList<>();
		for (Field entry : fields) {
			if (entry.getFieldNumber() == fieldNumber && entry.getWireType() == WIRE_LENGTH_DELIMITED) {
				List<Field> decoded = decodeSafe(entry.bytesValue);
				if (decoded != null) {
					out.add(decoded);
				}
			}
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * 非負整数を Base-128 Varint バイト列へエンコードする。
	 */
	public static byte[] encodeVarint(long value) {
		if (value < 0L) {
			throw new IllegalArgumentException("負の整数は varint エンコードできません");
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(10);
		long remaining = value;
		while (remaining >= 0x80L) {
			out.write((int) ((remaining & 0x7FL) | 0x80L));
			remaining >>>= 7;
		}
		out.write((int) (remaining & 0x7FL));
		return out.toByteArray();
	}

	/**
	 * 指定フィールド番号の Varint フィールドをエンコードする。
	 */
	public static byte[] encodeVarintField(int fieldNumber, long value) {
		if (fieldNumber <= 0 || fieldNumber > MAX_FIELD_NUMBER) {
			throw new IllegalArgumentException("フィールド番号は 1 以上を指定してください");
		}
		byte[] tagBytes = encodeVarint((((long) fieldNumber) << 3) | WIRE_VARINT);
		byte[] valBytes = encodeVarint(value);
		byte[] out = new byte[tagBytes.length + valBytes.length];
		System.arraycopy(tagBytes, 0, out, 0, tagBytes.length);
		System.arraycopy(valBytes, 0, out, tagBytes.length, valBytes.length);
		return out;
	}

	/**
	 * 指定フィールド番号の length-delimited フィールドをエンコードする。
	 */
	public static byte[] encodeBytesField(int fieldNumber, byte[] payload) {
		if (fieldNumber <= 0 || fieldNumber > MAX_FIELD_NUMBER) {
			throw new IllegalArgumentException("フィールド番号は 1 以上を指定してください");
		}
		if (payload == null) {
			throw new IllegalArgumentException("ペイロードが null です");
		}
		byte[] tagBytes = encodeVarint((((long) fieldNumber) << 3) | WIRE_LENGTH_DELIMITED);
		byte[] lenBytes = encodeVarint(payload.length);
		byte[] out = new byte[tagBytes.length + lenBytes.length + payload.length];
		System.arraycopy(tagBytes, 0, out, 0, tagBytes.length);
		System.arraycopy(lenBytes, 0, out, tagBytes.length, lenBytes.length);
		System.arraycopy(payload, 0, out, tagBytes.length + lenBytes.length, payload.length);
		return out;
	}

	/**
	 * 指定フィールド番号の文字列フィールドを UTF-8 length-delimited としてエンコードする。
	 */
	public static byte[] encodeStringField(int fieldNumber, String value) {
		if (value == null) {
			throw new IllegalArgumentException("文字列値が null です");
		}
		return encodeBytesField(fieldNumber, value.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Base-128 Varint を 1 つ読み出す（10 バイト上限・切り詰め・オーバーフロー検知付き）。
	 */
	private static long readVarint(byte[] bytes, int[] posRef, int totalLen) {
		long result = 0L;
		int shift = 0;
		int pos = posRef[0];

		for (int i = 0; i < 10; i++) {
			if (pos >= totalLen) {
				throw new IllegalArgumentException("varint の途中でデータが終わっています");
			}
			int b = bytes[pos] & 0xFF;
			pos++;

			if (i == 9 && (b & 0xFE) != 0) {
				throw new IllegalArgumentException("varint が 64-bit 範囲を超過しています");
			}

			result |= ((long) (b & 0x7F)) << shift;
			if ((b & 0x80) == 0) {
				posRef[0] = pos;
				return result;
			}
			shift += 7;
		}

		throw new IllegalArgumentException("varint が 10 バイトを超過しています");
	}
}
