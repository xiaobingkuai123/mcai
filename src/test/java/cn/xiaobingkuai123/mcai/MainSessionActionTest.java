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
        assertSame(LIST, click(14, Material.BOOK, true, false, false));
        assertSame(CREATE, click(16, Material.WRITABLE_BOOK, true, false, true));
        assertSame(SERVER, click(20, Material.COMPASS, false, true, true));
        assertSame(CLEAR, click(22, Material.BARRIER, true, false, true));
        assertSame(SERVER, click(21, Material.COMPASS, false, true, false));
        assertSame(CLEAR, click(23, Material.BARRIER, true, false, false));
        assertNull(click(20, Material.COMPASS, true, false, true));
        assertNull(click(14, Material.BOOK, false, true, true));
        assertNull(click(16, Material.BOOK, true, true, true));
        assertNull(click(24, Material.BLACK_STAINED_GLASS_PANE, true, true, false));
    }
}
