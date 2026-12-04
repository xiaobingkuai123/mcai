package cn.xiaobingkuai123.mcai;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;

import static cn.xiaobingkuai123.mcai.MainSessionAction.*;
import static org.junit.jupiter.api.Assertions.*;

class MainSessionActionTest {
    @Test void javaMenuLayoutAndClickPermissions() {
        assertEquals(List.of(LIST, CREATE, CLEAR), visible(true, false));
        assertEquals(List.of(LIST, CREATE, SERVER, CLEAR), visible(true, true));
        assertEquals(List.of(SERVER), visible(false, true));
        assertTrue(visible(false, false).isEmpty());
        assertSame(LIST, click(14, Material.BOOK, true, false));
        assertSame(CREATE, click(16, Material.WRITABLE_BOOK, true, false));
        assertSame(SERVER, click(20, Material.COMPASS, false, true));
        assertSame(CLEAR, click(22, Material.BARRIER, true, false));
        assertNull(click(20, Material.COMPASS, true, false));
        assertNull(click(14, Material.BOOK, false, true));
        assertNull(click(16, Material.BOOK, true, true));
        for (int reserved : List.of(0, 8, 10, 12, 24)) {
            assertTrue(visible(true, true).stream().noneMatch(action -> action.slot == reserved));
        }
    }
}
