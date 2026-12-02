package dev.justaclient.media;

import java.util.Locale;

/** Reads the system's music player. One implementation per operating system. */
public interface MediaSource extends AutoCloseable {
	enum Command {
		TOGGLE,
		NEXT,
		PREVIOUS
	}

	/** The latest reading. Called from the poll thread only. */
	MediaState poll();

	/** Sends a media key to the player. Called from the poll thread only. */
	void send(Command command);

	@Override
	void close();

	/**
	 * Asks to be told, from any thread, when a new reading is ready that differs from the last, so it can be shown at
	 * once instead of at the next poll. Sources that only know when asked ignore this.
	 */
	default void onChange(Runnable listener) {
	}

	/**
	 * The source for this operating system. {@code spotifyOnly} ignores other players such as browsers. {@code hum} adds
	 * the direct line to Hum, the background music player, which is used whenever Hum is running.
	 */
	static MediaSource create(boolean spotifyOnly, boolean hum) {
		if (Boolean.getBoolean("justaclient.mediaDemo")) {
			return new DemoSource();
		}
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			MediaSource windows = new WindowsSource(spotifyOnly);
			return hum ? new HumSource(windows) : windows;
		}
		if (os.contains("mac")) {
			return new MacSource();
		}
		MediaSource linux = new LinuxSource(spotifyOnly);
		// Hum is a Windows program; its pretend twin (-Djustaclient.humDemo=true) answers anywhere.
		return hum && Boolean.getBoolean("justaclient.humDemo") ? new HumSource(linux) : linux;
	}
}
