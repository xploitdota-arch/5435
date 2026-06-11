package ru.purple;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.HashSet;
import java.util.Set;

/**
 * Управляет «зелёной обводкой» (glow) друзей.
 *
 * Особенность: glow в Minecraft — это эффект, который видят ВСЕ.
 * Чтобы каждый игрок видел зелёным только СВОИХ друзей, используется приём:
 *  - У каждого игрока свой Scoreboard (через PlayerScoreboards).
 *  - На своём scoreboard'е игрок A добавляет команду "purple_friends" с цветом GREEN,
 *    и кладёт туда entry = ник друга B.
 *  - Когда B надевает свечение (которое видно глобально),
 *    A видит его зелёным, а остальные — белым.
 *
 * Реализация:
 *  - У каждого онлайн-игрока создаётся СОБСТВЕННЫЙ scoreboard.
 *  - Друг получает PotionEffect GLOWING (бесконечный, без иконки).
 *  - В личном scoreboard'е каждого друга-наблюдателя добавляется команда с цветом GREEN
 *    и его entry-имя.
 */
public class GlowManager {

    private static final String TEAM_NAME = "purple_friends";

    private final PurpleStatusPlugin plugin;

    public GlowManager(PurpleStatusPlugin plugin) {
        this.plugin = plugin;
    }

    /** Полное обновление обводок для игрока {viewer} — видит зелёным своих друзей. */
    public void refreshFor(Player viewer) {
        if (viewer == null || !viewer.isOnline()) return;
        try {
            Scoreboard sb = viewer.getScoreboard();
            // если у игрока ещё main scoreboard — выдаём личный
            Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
            if (sb == null || sb == main) {
                sb = Bukkit.getScoreboardManager().getNewScoreboard();
                viewer.setScoreboard(sb);
            }

            Team team = sb.getTeam(TEAM_NAME);
            if (team == null) {
                team = sb.registerNewTeam(TEAM_NAME);
                team.color(NamedTextColor.GREEN);
                team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.ALWAYS);
                team.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.ALWAYS);
            }

            // Соберём актуальный список друзей этого зрителя (по нику)
            Set<String> wantNames = new HashSet<>();
            for (String fKey : plugin.getFriends().getFriends(viewer.getName())) {
                wantNames.add(plugin.getFriends().display(fKey));
            }

            // Убираем из команды тех, кто перестал быть другом
            Set<String> current = new HashSet<>(team.getEntries());
            for (String entry : current) {
                if (!containsIgnoreCase(wantNames, entry)) team.removeEntry(entry);
            }
            // Добавляем новых друзей
            for (String f : wantNames) {
                if (!team.hasEntry(f)) team.addEntry(f);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("GlowManager.refreshFor(" + viewer.getName() + "): " + e.getMessage());
        }
    }

    private static boolean containsIgnoreCase(Set<String> set, String name) {
        for (String s : set) if (s.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Включает свечение у игрока (видит весь сервер, но цвет — индивидуальный). */
    public void enableGlow(Player target) {
        if (target == null || !target.isOnline()) return;
        try { target.setGlowing(true); } catch (Exception ignored) {}
    }

    public void disableGlow(Player target) {
        if (target == null) return;
        try { target.setGlowing(false); } catch (Exception ignored) {}
    }

    /**
     * Для каждого онлайн-игрока:
     *   - если он чей-то друг (хотя бы у одного онлайн-игрока) → glow ON
     *   - иначе → glow OFF
     * И обновляет teams у наблюдателей.
     */
    public void refreshAll() {
        for (Player viewer : Bukkit.getOnlinePlayers()) refreshFor(viewer);
        for (Player target : Bukkit.getOnlinePlayers()) {
            boolean someoneSeesAsFriend = false;
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (viewer.equals(target)) continue;
                if (plugin.getFriends().areFriends(viewer.getName(), target.getName())) {
                    someoneSeesAsFriend = true;
                    break;
                }
            }
            if (someoneSeesAsFriend) enableGlow(target);
            else disableGlow(target);
        }
    }
}
