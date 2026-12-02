package dev.justaclient.common.hum;

import java.util.ArrayList;
import java.util.List;

/**
 * One answer from Hum, the background music player, over its control channel. An answer is a line of fields with a tab
 * between them: first {@code ok} or {@code error}, then {@code key=value} pairs. A key can come more than once (one
 * {@code t=} for every song of a playlist). Plain Java, shared by every Minecraft version.
 */
public final class HumReply {
	/** Separates the parts of one value, as in {@code list=Chill<0x1F>12<0x1F>1}. */
	public static final char UNIT = '\u001F';

	private final boolean ok;
	private final List<String> keys = new ArrayList<>();
	private final List<String> values = new ArrayList<>();

	private HumReply(boolean ok) {
		this.ok = ok;
	}

	public static HumReply parse(String line) {
		String[] parts = line.split("\t", -1);
		HumReply reply = new HumReply(parts.length > 0 && parts[0].equals("ok"));
		for (int i = 1; i < parts.length; i++) {
			int eq = parts[i].indexOf('=');
			if (eq < 0) {
				continue;
			}
			reply.keys.add(parts[i].substring(0, eq));
			reply.values.add(unescape(parts[i].substring(eq + 1)));
		}
		return reply;
	}

	public boolean ok() {
		return ok;
	}

	public boolean has(String key) {
		return keys.contains(key);
	}

	/** The first value for {@code key}, or an empty string. */
	public String get(String key) {
		int i = keys.indexOf(key);
		return i < 0 ? "" : values.get(i);
	}

	/** The first value for {@code key} as a number, or 0. */
	public long number(String key) {
		try {
			return Long.parseLong(get(key));
		} catch (NumberFormatException e) {
			return 0L;
		}
	}

	/** Every value for {@code key}, in order. */
	public List<String> all(String key) {
		List<String> out = new ArrayList<>();
		for (int i = 0; i < keys.size(); i++) {
			if (keys.get(i).equals(key)) {
				out.add(values.get(i));
			}
		}
		return out;
	}

	/** Undoes {@link #escape}. */
	static String unescape(String value) {
		if (value.indexOf('\\') < 0) {
			return value;
		}
		StringBuilder out = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c != '\\' || i + 1 >= value.length()) {
				out.append(c);
				continue;
			}
			char next = value.charAt(++i);
			switch (next) {
				case 't' -> out.append('\t');
				case 'n' -> out.append('\n');
				case 'r' -> out.append('\r');
				default -> out.append(next);
			}
		}
		return out.toString();
	}

	/** Writes a value so that it stays on one line and inside one field. */
	static String escape(String value) {
		return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
	}
}
