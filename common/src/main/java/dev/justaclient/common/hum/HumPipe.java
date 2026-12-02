package dev.justaclient.common.hum;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Hum's named pipe, opened the way Windows lets any program open one: as a file. Requests and answers are single lines
 * and strictly take turns, so whatever arrives after a request, up to the end of a line, is its answer.
 */
final class HumPipe implements HumLink.Transport {
	private final RandomAccessFile pipe;
	private final byte[] chunk = new byte[16 * 1024];

	/** Fails when no Hum is listening. Only for Windows: anywhere else this would make an ordinary file of that name. */
	HumPipe(String path) throws IOException {
		pipe = new RandomAccessFile(path, "rw");
	}

	@Override
	public String ask(String request) throws IOException {
		pipe.write((request + "\n").getBytes(StandardCharsets.UTF_8));
		ByteArrayOutputStream answer = new ByteArrayOutputStream(512);
		while (true) {
			int got = pipe.read(chunk);
			if (got < 0) {
				throw new EOFException("Hum closed the pipe");
			}
			answer.write(chunk, 0, got);
			if (got > 0 && chunk[got - 1] == '\n') {
				break;
			}
		}
		byte[] bytes = answer.toByteArray();
		int end = bytes.length - 1;
		if (end > 0 && bytes[end - 1] == '\r') {
			end--;
		}
		return new String(bytes, 0, end, StandardCharsets.UTF_8);
	}

	@Override
	public void close() {
		try {
			pipe.close();
		} catch (IOException e) {
			// Gone already.
		}
	}
}
