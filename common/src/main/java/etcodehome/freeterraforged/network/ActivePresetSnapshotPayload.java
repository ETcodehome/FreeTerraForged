package etcodehome.freeterraforged.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.BiomeParameterEntry;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedClimateAxis;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedClimateCriterion;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedInjectorKind;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedInjectorRule;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedPreviewData;
import etcodehome.freeterraforged.data.worldgen.preset.settings.ActivePresetSnapshot.LithostitchedRegionRule;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Purpose-routed transport for a server-authoritative active-preset snapshot. */
public record ActivePresetSnapshotPayload(
	ResourceLocation purpose,
	ActivePresetSnapshot snapshot
) implements CustomPacketPayload {
	private static final int MAX_TEXT_LENGTH = 1_048_576;
	private static final int MAX_COMPRESSED_CONFIG_LENGTH = 1_048_576;
	private static final int MAX_CONFIG_LENGTH = 4 * 1024 * 1024;
	private static final int MAX_COMPRESSED_BIOME_PARAMS_LENGTH = 524_288;
	private static final int MAX_UNCOMPRESSED_BIOME_PARAMS_LENGTH = 8 * 1024 * 1024;
	private static final int MAX_BIOME_PALETTE_SIZE = 65_536;
	private static final int MAX_BIOME_PARAM_ENTRIES = 262_144;
	private static final int MAX_COMPRESSED_LITHOSTITCHED_LENGTH = 524_288;
	private static final int MAX_UNCOMPRESSED_LITHOSTITCHED_LENGTH = 8 * 1024 * 1024;
	private static final int MAX_LITHOSTITCHED_INJECTORS = 16_384;
	private static final int MAX_LITHOSTITCHED_REGIONS = 16_384;
	private static final int MAX_LITHOSTITCHED_TARGETS = 65_536;
	private static final int MAX_LITHOSTITCHED_CRITERIA = 256;

	public static final Type<ActivePresetSnapshotPayload> TYPE = new Type<>(
		FTFCommon.location("active_preset_snapshot")
	);
	public static final StreamCodec<FriendlyByteBuf, ActivePresetSnapshotPayload> CODEC = StreamCodec.of(
		ActivePresetSnapshotPayload::encode,
		ActivePresetSnapshotPayload::decode
	);

	public ActivePresetSnapshotPayload {
		purpose = Objects.requireNonNull(purpose, "purpose");
		snapshot = Objects.requireNonNull(snapshot, "snapshot");
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	private static void encode(FriendlyByteBuf buffer, ActivePresetSnapshotPayload payload) {
		ActivePresetSnapshot snapshot = payload.snapshot();
		buffer.writeResourceLocation(payload.purpose());
		buffer.writeUtf(snapshot.presetJson(), MAX_TEXT_LENGTH);
		buffer.writeUtf(snapshot.dimension(), 32767);
		buffer.writeLong(snapshot.seed());
		buffer.writeInt(snapshot.playerX());
		buffer.writeInt(snapshot.playerZ());
		buffer.writeInt(snapshot.spawnX());
		buffer.writeInt(snapshot.spawnZ());
		buffer.writeByteArray(compress(snapshot.biomeReplacements()));
		buffer.writeByteArray(compressBiomeParameters(snapshot.biomeParameters()));
		buffer.writeByteArray(compressLithostitched(snapshot.lithostitched()));
	}

	private static ActivePresetSnapshotPayload decode(FriendlyByteBuf buffer) {
		ResourceLocation purpose = buffer.readResourceLocation();
		String presetJson = buffer.readUtf(MAX_TEXT_LENGTH);
		String dimension = buffer.readUtf(32767);
		long seed = buffer.readLong();
		int playerX = buffer.readInt();
		int playerZ = buffer.readInt();
		int spawnX = buffer.readInt();
		int spawnZ = buffer.readInt();
		String biomeReplacements = decompress(buffer.readByteArray(MAX_COMPRESSED_CONFIG_LENGTH));
		List<BiomeParameterEntry> biomeParameters = decompressBiomeParameters(
			buffer.readByteArray(MAX_COMPRESSED_BIOME_PARAMS_LENGTH)
		);
		LithostitchedPreviewData lithostitched = buffer.isReadable()
			? decompressLithostitched(buffer.readByteArray(MAX_COMPRESSED_LITHOSTITCHED_LENGTH))
			: LithostitchedPreviewData.EMPTY;
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			presetJson,
			dimension,
			seed,
			playerX,
			playerZ,
			spawnX,
			spawnZ,
			biomeReplacements,
			biomeParameters,
			lithostitched
		);
		return new ActivePresetSnapshotPayload(purpose, snapshot);
	}

	private static byte[] compress(String value) {
		byte[] input = value.getBytes(StandardCharsets.UTF_8);
		if (input.length > MAX_CONFIG_LENGTH) {
			throw new IllegalArgumentException("Biome replacement config exceeds the 4 MiB payload limit");
		}
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
				gzip.write(input);
			}
			byte[] compressed = bytes.toByteArray();
			if (compressed.length > MAX_COMPRESSED_CONFIG_LENGTH) {
				throw new IllegalArgumentException("Compressed biome replacement config exceeds the 1 MiB payload limit");
			}
			return compressed;
		} catch (IOException failure) {
			throw new IllegalStateException("Failed to compress biome replacement config", failure);
		}
	}

	private static String decompress(byte[] compressed) {
		try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
			byte[] value = gzip.readNBytes(MAX_CONFIG_LENGTH + 1);
			if (value.length > MAX_CONFIG_LENGTH || gzip.read() != -1) {
				throw new IllegalArgumentException("Biome replacement config exceeds the 4 MiB payload limit");
			}
			return new String(value, StandardCharsets.UTF_8);
		} catch (IOException failure) {
			throw new IllegalArgumentException("Invalid compressed biome replacement config", failure);
		}
	}

	private static byte[] compressBiomeParameters(List<BiomeParameterEntry> entries) {
		if (entries.isEmpty()) {
			return new byte[0];
		}
		if (entries.size() > MAX_BIOME_PARAM_ENTRIES) {
			throw new IllegalArgumentException(
				"Biome parameter table exceeds the " + MAX_BIOME_PARAM_ENTRIES + "-entry payload limit"
			);
		}
		Map<String, Integer> palette = new LinkedHashMap<>();
		for (BiomeParameterEntry entry : entries) {
			palette.computeIfAbsent(entry.biomeId(), ignored -> palette.size());
		}
		if (palette.size() > MAX_BIOME_PALETTE_SIZE) {
			throw new IllegalArgumentException(
				"Biome parameter palette exceeds the " + MAX_BIOME_PALETTE_SIZE + "-entry payload limit"
			);
		}
		try {
			ByteArrayOutputStream raw = new ByteArrayOutputStream();
			try (DataOutputStream out = new DataOutputStream(raw)) {
				writeVarInt(out, palette.size());
				for (String biomeId : palette.keySet()) {
					out.writeUTF(biomeId);
				}
				writeVarInt(out, entries.size());
				for (BiomeParameterEntry entry : entries) {
					writeVarInt(out, palette.get(entry.biomeId()));
					writeSignedVarLong(out, entry.temperatureMin());
					writeSignedVarLong(out, entry.temperatureMax());
					writeSignedVarLong(out, entry.humidityMin());
					writeSignedVarLong(out, entry.humidityMax());
					writeSignedVarLong(out, entry.continentalnessMin());
					writeSignedVarLong(out, entry.continentalnessMax());
					writeSignedVarLong(out, entry.erosionMin());
					writeSignedVarLong(out, entry.erosionMax());
					writeSignedVarLong(out, entry.depthMin());
					writeSignedVarLong(out, entry.depthMax());
					writeSignedVarLong(out, entry.weirdnessMin());
					writeSignedVarLong(out, entry.weirdnessMax());
					writeSignedVarLong(out, entry.offset());
				}
			}
			byte[] uncompressed = raw.toByteArray();
			if (uncompressed.length > MAX_UNCOMPRESSED_BIOME_PARAMS_LENGTH) {
				throw new IllegalArgumentException("Biome parameter table exceeds the 8 MiB uncompressed payload limit");
			}
			ByteArrayOutputStream compressedBytes = new ByteArrayOutputStream();
			try (GZIPOutputStream gzip = new GZIPOutputStream(compressedBytes)) {
				gzip.write(uncompressed);
			}
			byte[] compressed = compressedBytes.toByteArray();
			if (compressed.length > MAX_COMPRESSED_BIOME_PARAMS_LENGTH) {
				throw new IllegalArgumentException("Compressed biome parameter table exceeds the 512 KiB payload limit");
			}
			return compressed;
		} catch (IOException failure) {
			throw new IllegalStateException("Failed to compress biome parameter table", failure);
		}
	}

	private static List<BiomeParameterEntry> decompressBiomeParameters(byte[] compressed) {
		if (compressed.length == 0) {
			return List.of();
		}
		byte[] raw;
		try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
			raw = gzip.readNBytes(MAX_UNCOMPRESSED_BIOME_PARAMS_LENGTH + 1);
			if (raw.length > MAX_UNCOMPRESSED_BIOME_PARAMS_LENGTH || gzip.read() != -1) {
				throw new IllegalArgumentException("Biome parameter table exceeds the 8 MiB uncompressed payload limit");
			}
		} catch (IOException failure) {
			throw new IllegalArgumentException("Invalid compressed biome parameter table", failure);
		}
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
			int paletteSize = readVarInt(in);
			if (paletteSize < 0 || paletteSize > MAX_BIOME_PALETTE_SIZE) {
				throw new IllegalArgumentException("Invalid biome parameter palette size: " + paletteSize);
			}
			String[] palette = new String[paletteSize];
			for (int i = 0; i < paletteSize; i++) {
				palette[i] = in.readUTF();
			}
			int entryCount = readVarInt(in);
			if (entryCount < 0 || entryCount > MAX_BIOME_PARAM_ENTRIES) {
				throw new IllegalArgumentException("Invalid biome parameter entry count: " + entryCount);
			}
			List<BiomeParameterEntry> entries = new ArrayList<>(entryCount);
			for (int i = 0; i < entryCount; i++) {
				int biomeIndex = readVarInt(in);
				if (biomeIndex < 0 || biomeIndex >= paletteSize) {
					throw new IllegalArgumentException("Biome parameter palette index out of bounds: " + biomeIndex);
				}
				entries.add(new BiomeParameterEntry(
					palette[biomeIndex],
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in),
					readSignedVarLong(in)
				));
			}
			return List.copyOf(entries);
		} catch (IOException failure) {
			throw new IllegalArgumentException("Invalid biome parameter table encoding", failure);
		}
	}

	private static byte[] compressLithostitched(LithostitchedPreviewData data) {
		if (data.isEmpty()) {
			return new byte[0];
		}
		if (data.injectors().size() > MAX_LITHOSTITCHED_INJECTORS) {
			throw new IllegalArgumentException(
				"Lithostitched preview injectors exceed the " + MAX_LITHOSTITCHED_INJECTORS + "-entry payload limit"
			);
		}
		if (data.regions().size() > MAX_LITHOSTITCHED_REGIONS) {
			throw new IllegalArgumentException(
				"Lithostitched preview regions exceed the " + MAX_LITHOSTITCHED_REGIONS + "-entry payload limit"
			);
		}
		Map<String, Integer> palette = new LinkedHashMap<>();
		for (LithostitchedInjectorRule injector : data.injectors()) {
			palette.computeIfAbsent(injector.id(), ignored -> palette.size());
			for (String target : injector.targetBiomeIds()) {
				palette.computeIfAbsent(target, ignored -> palette.size());
			}
			injector.outputBiomeId().ifPresent(id -> palette.computeIfAbsent(id, ignored -> palette.size()));
			for (BiomeParameterEntry entry : injector.dispatchPoints()) {
				palette.computeIfAbsent(entry.biomeId(), ignored -> palette.size());
			}
			injector.regionId().ifPresent(id -> palette.computeIfAbsent(id, ignored -> palette.size()));
		}
		for (LithostitchedRegionRule region : data.regions()) {
			palette.computeIfAbsent(region.id(), ignored -> palette.size());
			for (String biomeId : region.biomeIds()) {
				palette.computeIfAbsent(biomeId, ignored -> palette.size());
			}
		}
		if (palette.size() > MAX_BIOME_PALETTE_SIZE) {
			throw new IllegalArgumentException(
				"Lithostitched preview string palette exceeds the " + MAX_BIOME_PALETTE_SIZE + "-entry payload limit"
			);
		}
		try {
			ByteArrayOutputStream raw = new ByteArrayOutputStream();
			try (DataOutputStream out = new DataOutputStream(raw)) {
				out.writeBoolean(data.nativeRegionFunctionPresent());
				writeVarInt(out, palette.size());
				for (String id : palette.keySet()) {
					out.writeUTF(id);
				}
				writeVarInt(out, data.injectors().size());
				for (LithostitchedInjectorRule injector : data.injectors()) {
					writeVarInt(out, palette.get(injector.id()));
					writeSignedVarInt(out, injector.encounterOrder());
					writeSignedVarInt(out, injector.priority());
					out.writeByte(injector.kind().ordinal());
					writeVarInt(out, injector.targetBiomeIds().size());
					for (String target : injector.targetBiomeIds()) {
						writeVarInt(out, palette.get(target));
					}
					if (injector.outputBiomeId().isPresent()) {
						out.writeBoolean(true);
						writeVarInt(out, palette.get(injector.outputBiomeId().orElseThrow()));
					} else {
						out.writeBoolean(false);
					}
					writeVarInt(out, injector.dispatchPoints().size());
					for (BiomeParameterEntry entry : injector.dispatchPoints()) {
						writeVarInt(out, palette.get(entry.biomeId()));
						writeSignedVarLong(out, entry.temperatureMin());
						writeSignedVarLong(out, entry.temperatureMax());
						writeSignedVarLong(out, entry.humidityMin());
						writeSignedVarLong(out, entry.humidityMax());
						writeSignedVarLong(out, entry.continentalnessMin());
						writeSignedVarLong(out, entry.continentalnessMax());
						writeSignedVarLong(out, entry.erosionMin());
						writeSignedVarLong(out, entry.erosionMax());
						writeSignedVarLong(out, entry.depthMin());
						writeSignedVarLong(out, entry.depthMax());
						writeSignedVarLong(out, entry.weirdnessMin());
						writeSignedVarLong(out, entry.weirdnessMax());
						writeSignedVarLong(out, entry.offset());
					}
					writeVarInt(out, injector.climateCriteria().size());
					for (LithostitchedClimateCriterion criterion : injector.climateCriteria()) {
						out.writeByte(criterion.axis().ordinal());
						out.writeDouble(criterion.minInclusive());
						out.writeDouble(criterion.maxInclusive());
					}
					if (injector.regionId().isPresent()) {
						out.writeBoolean(true);
						writeVarInt(out, palette.get(injector.regionId().orElseThrow()));
					} else {
						out.writeBoolean(false);
					}
				}
				writeVarInt(out, data.regions().size());
				for (LithostitchedRegionRule region : data.regions()) {
					writeVarInt(out, palette.get(region.id()));
					writeSignedVarInt(out, region.weight());
					writeVarInt(out, region.biomeIds().size());
					for (String biomeId : region.biomeIds()) {
						writeVarInt(out, palette.get(biomeId));
					}
				}
			}
			byte[] uncompressed = raw.toByteArray();
			if (uncompressed.length > MAX_UNCOMPRESSED_LITHOSTITCHED_LENGTH) {
				throw new IllegalArgumentException(
					"Lithostitched preview payload exceeds the 8 MiB uncompressed limit"
				);
			}
			ByteArrayOutputStream compressedBytes = new ByteArrayOutputStream();
			try (GZIPOutputStream gzip = new GZIPOutputStream(compressedBytes)) {
				gzip.write(uncompressed);
			}
			byte[] compressed = compressedBytes.toByteArray();
			if (compressed.length > MAX_COMPRESSED_LITHOSTITCHED_LENGTH) {
				throw new IllegalArgumentException(
					"Compressed Lithostitched preview payload exceeds the 512 KiB limit"
				);
			}
			return compressed;
		} catch (IOException failure) {
			throw new IllegalStateException("Failed to compress Lithostitched preview payload", failure);
		}
	}

	private static LithostitchedPreviewData decompressLithostitched(byte[] compressed) {
		if (compressed.length == 0) {
			return LithostitchedPreviewData.EMPTY;
		}
		byte[] raw;
		try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
			raw = gzip.readNBytes(MAX_UNCOMPRESSED_LITHOSTITCHED_LENGTH + 1);
			if (raw.length > MAX_UNCOMPRESSED_LITHOSTITCHED_LENGTH || gzip.read() != -1) {
				throw new IllegalArgumentException(
					"Lithostitched preview payload exceeds the 8 MiB uncompressed limit"
				);
			}
		} catch (IOException failure) {
			throw new IllegalArgumentException("Invalid compressed Lithostitched preview payload", failure);
		}
		LithostitchedInjectorKind[] kinds = LithostitchedInjectorKind.values();
		LithostitchedClimateAxis[] axes = LithostitchedClimateAxis.values();
		try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
			boolean nativeRegionFunctionPresent = in.readBoolean();
			int paletteSize = readVarInt(in);
			if (paletteSize < 0 || paletteSize > MAX_BIOME_PALETTE_SIZE) {
				throw new IllegalArgumentException("Invalid Lithostitched palette size: " + paletteSize);
			}
			String[] palette = new String[paletteSize];
			for (int i = 0; i < paletteSize; i++) {
				palette[i] = in.readUTF();
			}
			int injectorCount = readVarInt(in);
			if (injectorCount < 0 || injectorCount > MAX_LITHOSTITCHED_INJECTORS) {
				throw new IllegalArgumentException("Invalid Lithostitched injector count: " + injectorCount);
			}
			List<LithostitchedInjectorRule> injectors = new ArrayList<>(injectorCount);
			for (int i = 0; i < injectorCount; i++) {
				String id = paletteEntry(palette, readVarInt(in));
				int encounterOrder = readSignedVarInt(in);
				int priority = readSignedVarInt(in);
				int kindOrdinal = in.readUnsignedByte();
				if (kindOrdinal >= kinds.length) {
					throw new IllegalArgumentException("Invalid Lithostitched injector kind: " + kindOrdinal);
				}
				LithostitchedInjectorKind kind = kinds[kindOrdinal];
				int targetCount = readVarInt(in);
				if (targetCount < 0 || targetCount > MAX_LITHOSTITCHED_TARGETS) {
					throw new IllegalArgumentException("Invalid Lithostitched target count: " + targetCount);
				}
				List<String> targets = new ArrayList<>(targetCount);
				for (int j = 0; j < targetCount; j++) {
					targets.add(paletteEntry(palette, readVarInt(in)));
				}
				Optional<String> output = in.readBoolean()
					? Optional.of(paletteEntry(palette, readVarInt(in)))
					: Optional.empty();
				int pointCount = readVarInt(in);
				if (pointCount < 0 || pointCount > MAX_BIOME_PARAM_ENTRIES) {
					throw new IllegalArgumentException("Invalid Lithostitched dispatch point count: " + pointCount);
				}
				List<BiomeParameterEntry> points = new ArrayList<>(pointCount);
				for (int j = 0; j < pointCount; j++) {
					points.add(new BiomeParameterEntry(
						paletteEntry(palette, readVarInt(in)),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in),
						readSignedVarLong(in)
					));
				}
				int criteriaCount = readVarInt(in);
				if (criteriaCount < 0 || criteriaCount > MAX_LITHOSTITCHED_CRITERIA) {
					throw new IllegalArgumentException("Invalid Lithostitched criteria count: " + criteriaCount);
				}
				List<LithostitchedClimateCriterion> criteria = new ArrayList<>(criteriaCount);
				for (int j = 0; j < criteriaCount; j++) {
					int axisOrdinal = in.readUnsignedByte();
					if (axisOrdinal >= axes.length) {
						throw new IllegalArgumentException("Invalid Lithostitched climate axis: " + axisOrdinal);
					}
					criteria.add(new LithostitchedClimateCriterion(
						axes[axisOrdinal], in.readDouble(), in.readDouble()
					));
				}
				Optional<String> regionId = in.readBoolean()
					? Optional.of(paletteEntry(palette, readVarInt(in)))
					: Optional.empty();
				injectors.add(new LithostitchedInjectorRule(
					id, encounterOrder, priority, kind, targets, output, points, criteria, regionId
				));
			}
			int regionCount = readVarInt(in);
			if (regionCount < 0 || regionCount > MAX_LITHOSTITCHED_REGIONS) {
				throw new IllegalArgumentException("Invalid Lithostitched region count: " + regionCount);
			}
			List<LithostitchedRegionRule> regions = new ArrayList<>(regionCount);
			for (int i = 0; i < regionCount; i++) {
				String id = paletteEntry(palette, readVarInt(in));
				int weight = readSignedVarInt(in);
				int biomeCount = readVarInt(in);
				if (biomeCount < 0 || biomeCount > MAX_LITHOSTITCHED_TARGETS) {
					throw new IllegalArgumentException("Invalid Lithostitched region biome count: " + biomeCount);
				}
				List<String> biomeIds = new ArrayList<>(biomeCount);
				for (int j = 0; j < biomeCount; j++) {
					biomeIds.add(paletteEntry(palette, readVarInt(in)));
				}
				regions.add(new LithostitchedRegionRule(id, weight, biomeIds));
			}
			return new LithostitchedPreviewData(nativeRegionFunctionPresent, injectors, regions);
		} catch (IOException failure) {
			throw new IllegalArgumentException("Invalid Lithostitched preview payload encoding", failure);
		}
	}

	private static String paletteEntry(String[] palette, int index) {
		if (index < 0 || index >= palette.length) {
			throw new IllegalArgumentException("Lithostitched palette index out of bounds: " + index);
		}
		return palette[index];
	}

	private static void writeSignedVarInt(DataOutputStream out, int value) throws IOException {
		int zigzag = (value << 1) ^ (value >> 31);
		writeVarInt(out, zigzag);
	}

	private static int readSignedVarInt(DataInputStream in) throws IOException {
		int zigzag = readVarInt(in);
		return (zigzag >>> 1) ^ -(zigzag & 1);
	}

	private static void writeVarInt(DataOutputStream out, int value) throws IOException {
		int remaining = value;
		while ((remaining & ~0x7F) != 0) {
			out.writeByte((remaining & 0x7F) | 0x80);
			remaining >>>= 7;
		}
		out.writeByte(remaining);
	}

	private static int readVarInt(DataInputStream in) throws IOException {
		int result = 0;
		int shift = 0;
		while (shift < 35) {
			int b = in.read();
			if (b < 0) {
				throw new EOFException("Unexpected end of biome parameter varint");
			}
			result |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return result;
			}
			shift += 7;
		}
		throw new IOException("Biome parameter varint exceeded 5 bytes");
	}

	private static void writeSignedVarLong(DataOutputStream out, long value) throws IOException {
		long zigzag = (value << 1) ^ (value >> 63);
		while ((zigzag & ~0x7FL) != 0L) {
			out.writeByte((int) ((zigzag & 0x7FL) | 0x80L));
			zigzag >>>= 7;
		}
		out.writeByte((int) zigzag);
	}

	private static long readSignedVarLong(DataInputStream in) throws IOException {
		long zigzag = 0L;
		int shift = 0;
		while (shift < 70) {
			int b = in.read();
			if (b < 0) {
				throw new EOFException("Unexpected end of biome parameter varlong");
			}
			zigzag |= (long) (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return (zigzag >>> 1) ^ -(zigzag & 1L);
			}
			shift += 7;
		}
		throw new IOException("Biome parameter varlong exceeded 10 bytes");
	}
}
