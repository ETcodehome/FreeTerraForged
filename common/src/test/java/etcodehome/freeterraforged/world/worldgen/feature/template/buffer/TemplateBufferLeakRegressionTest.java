package etcodehome.freeterraforged.world.worldgen.feature.template.buffer;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LevelAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Regression test for GitHub issue #441:
 * TemplateBuffer must clear its LevelAccessor and BlockPos references on clear().
 */
class TemplateBufferLeakRegressionTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Issue #441: TemplateBuffer.clear() nulls world and origin references and resets recorded indices")
	void templateBufferClearReleasesWorldAndOrigin() throws Exception {
		LevelAccessor dummyWorld = (LevelAccessor) Proxy.newProxyInstance(
			LevelAccessor.class.getClassLoader(),
			new Class<?>[] { LevelAccessor.class },
			(proxy, method, args) -> null
		);
		TemplateBuffer buffer = new TemplateBuffer();
		buffer.init(dummyWorld, new BlockPos(10, 64, 20), new Vec3i(-2, 0, -2), new Vec3i(2, 4, 2));
		buffer.record(0);
		buffer.record(5);

		Field worldField = TemplateBuffer.class.getDeclaredField("world");
		worldField.setAccessible(true);
		Field originField = TemplateBuffer.class.getDeclaredField("origin");
		originField.setAccessible(true);

		assertSame(dummyWorld, worldField.get(buffer));
		assertNotNull(originField.get(buffer));

		buffer.clear();

		assertNull(worldField.get(buffer), "TemplateBuffer.clear() must null world to prevent retaining closed worlds");
		assertNull(originField.get(buffer), "TemplateBuffer.clear() must null origin");
		assertFalse(buffer.next(), "TemplateBuffer.clear() must clear recorded block indices");
	}
}
