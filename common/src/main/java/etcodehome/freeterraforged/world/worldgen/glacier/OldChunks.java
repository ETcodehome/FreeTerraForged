package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.cell.rivermap.voronoi.HydrologyGraph;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The chunks a world already had when the addon first ran in it. Nothing of the addon reaches into them, so the land goes on across their edges as it
 * was. Which they are is read from the region files once and kept in the world (data/ftf_glaciers_old_chunks.dat): a waterfall must not vanish because
 * the chunk beside it has been made since.
 */
public final class OldChunks {
   private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
   private static final int MAGIC = 0x46474F31;
   private static volatile Map<Long, BitSet> known = Map.of();

   private OldChunks() {
   }

   /** Before the levels are made. */
   static void read(MinecraftServer server) {
      known = Map.of();
      boolean keepOffOldChunks = server.registryAccess().lookup(FTFRegistries.PRESET)
         .flatMap(registry -> registry.get(Preset.KEY))
         .map(holder -> holder.value().glaciers().keepOffOldChunks)
         .orElseGet(() -> PresetManager.PM.isLoaded ? PresetManager.PM.glacierSettings.keepOffOldChunks : true);
      if (!keepOffOldChunks) {
         return;
      }
      Path world = server.getWorldPath(LevelResource.ROOT);
      Path file = world.resolve("data").resolve("ftf_glaciers_old_chunks.dat");
      Path legacyFile = world.resolve("data").resolve("ftfglaciers_old_chunks.dat");
      try {
         if (Files.isRegularFile(file)) {
            known = load(file);
         } else if (Files.isRegularFile(legacyFile)) {
            known = load(legacyFile);
         } else {
            known = scan(world.resolve("region"));
            save(file, known);
         }
         int count = known.values().stream().mapToInt(BitSet::cardinality).sum();
         if (count > 0) {
            FTFCommon.LOGGER.info("{} chunks were in this world before glaciers and waterfalls; both keep off them", count);
         }
      } catch (IOException e) {
         FTFCommon.LOGGER.error("Could not tell which chunks this world already has", e);
      }
   }

   static void forget() {
      known = Map.of();
   }

   private static Map<Long, BitSet> scan(Path regions) throws IOException {
      Map<Long, BitSet> found = new HashMap<>();
      if (!Files.isDirectory(regions)) {
         return found;
      }
      ByteBuffer head = ByteBuffer.allocate(4096);
      try (DirectoryStream<Path> files = Files.newDirectoryStream(regions, "r.*.mca")) {
         for (Path file : files) {
            Matcher name = REGION.matcher(file.getFileName().toString());
            if (!name.matches()) {
               continue;
            }
            BitSet chunks = new BitSet(1024);
            try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ)) {
               head.clear();
               while (head.hasRemaining() && in.read(head) >= 0) {
                  // on
               }
            }
            for (int i = 0; i < head.position() / 4; i++) {
               if (head.getInt(i * 4) != 0) {
                  chunks.set(i);
               }
            }
            if (!chunks.isEmpty()) {
               found.put(Tiles.key(Integer.parseInt(name.group(1)), Integer.parseInt(name.group(2))), chunks);
            }
         }
      }
      return found;
   }

   private static void save(Path file, Map<Long, BitSet> chunks) throws IOException {
      Files.createDirectories(file.getParent());
      Path part = file.resolveSibling(file.getFileName() + ".part");
      try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(part)))) {
         out.writeInt(MAGIC);
         out.writeInt(chunks.size());
         for (Map.Entry<Long, BitSet> e : chunks.entrySet()) {
            out.writeLong(e.getKey());
            byte[] bits = e.getValue().toByteArray();
            out.writeInt(bits.length);
            out.write(bits);
         }
      }
      Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
   }

   private static Map<Long, BitSet> load(Path file) throws IOException {
      Map<Long, BitSet> found = new HashMap<>();
      try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(file)))) {
         if (in.readInt() != MAGIC) {
            throw new IOException(file + " is not ours");
         }
         for (int left = in.readInt(); left > 0; left--) {
            long key = in.readLong();
            byte[] bits = new byte[in.readInt()];
            in.readFully(bits);
            found.put(key, BitSet.valueOf(bits));
         }
      }
      return found;
   }

   static boolean any() {
      return !known.isEmpty();
   }

   /** Whether one of them lies in this area (blocks). */
   static boolean touch(int x0, int z0, int x1, int z1) {
      Map<Long, BitSet> chunks = known;
      if (chunks.isEmpty()) {
         return false;
      }
      for (int rz = z0 >> 9; rz <= z1 >> 9; rz++) {
         for (int rx = x0 >> 9; rx <= x1 >> 9; rx++) {
            BitSet of = chunks.get(Tiles.key(rx, rz));
            if (of == null) {
               continue;
            }
            int cx0 = Math.max(x0 >> 4, rx << 5), cx1 = Math.min(x1 >> 4, (rx << 5) + 31);
            for (int cz = Math.max(z0 >> 4, rz << 5); cz <= Math.min(z1 >> 4, (rz << 5) + 31); cz++) {
               int next = of.nextSetBit((cz & 31) * 32 + (cx0 & 31));
               if (next >= 0 && next <= (cz & 31) * 32 + (cx1 & 31)) {
                  return true;
               }
            }
         }
      }
      return false;
   }

   /** Whether a river's valley reaches into one of them. */
   static boolean touch(HydrologyGraph.RiverReach r) {
      if (known.isEmpty() || !touch((int)r.minX, (int)r.minZ, (int)r.maxX, (int)r.maxZ)) {
         return false;
      }
      for (int i = 1; i < r.xs.length; i++) {
         float far = 16.0F + (r.vertexInfluence == null ? r.maxInfluenceRadius : Math.max(r.vertexInfluence[i], r.vertexInfluence[i - 1]));
         if (touch((int)(Math.min(r.xs[i - 1], r.xs[i]) - far), (int)(Math.min(r.zs[i - 1], r.zs[i]) - far), (int)(Math.max(r.xs[i - 1], r.xs[i]) + far), (int)(Math.max(r.zs[i - 1], r.zs[i]) + far))) {
            return true;
         }
      }
      return false;
   }
}
