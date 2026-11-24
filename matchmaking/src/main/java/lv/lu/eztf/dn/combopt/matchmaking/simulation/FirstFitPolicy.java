package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import lv.lu.eztf.dn.combopt.matchmaking.domain.*;
import java.util.*;
import java.util.stream.Collectors;

/** First fit: parties before solo players, longest waiting first within each group. */
public class FirstFitPolicy implements MatchmakingPolicy {

    @Override
    public Game match(Game game) {
        // A party must be handled as one indivisible unit.
        Map<String, List<Player>> groups = new LinkedHashMap<>();
        for (Player player : game.getPlayerList()) {
            String key = player.getParty() == null
                    ? "player:" + player.getId()
                    : "party:" + player.getParty().getPartyId();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(player);
        }

        List<List<Player>> units = new ArrayList<>(groups.values());
        // Try parties first; within parties and solo players, longest waiting first.
        units.sort(Comparator
                .comparing((List<Player> unit) -> unit.get(0).getParty() == null)
                .thenComparing(Comparator.comparingInt((List<Player> unit) -> unit.stream()
                        .mapToInt(p -> p.getWaitingTime() == null ? 0 : p.getWaitingTime())
                        .max().orElse(0)).reversed()));

        Map<Team, List<Player>> assigned = new LinkedHashMap<>();
        for (Team team : game.getTeamList()) {
            assigned.put(team, new ArrayList<>());
        }

        for (List<Player> unit : units) {
            for (Team team : game.getTeamList()) {
                List<Player> candidate = new ArrayList<>(assigned.get(team));
                candidate.addAll(unit);

                if (candidate.size() > team.getNrOfPlayers()) continue;
                // Reserve enough open slots to satisfy missing required roles.
                if (missingRoles(team, candidate) > team.getNrOfPlayers() - candidate.size()) continue;

                assigned.get(team).addAll(unit);
                unit.forEach(p -> p.setAssignedTeam(team));
                break;
            }
        }

        // Only complete opposing team pairs are allowed to leave the queue.
        for (Team team : game.getTeamList()) {
            Team opponent = team.getOpponent();
            if (!complete(team, assigned.get(team))
                    || opponent == null
                    || !complete(opponent, assigned.get(opponent))) {
                assigned.get(team).forEach(p -> p.setAssignedTeam(null));
            }
        }
        return game;
    }

    private static boolean complete(Team team, List<Player> players) {
        return players != null && players.size() == team.getNrOfPlayers()
                && missingRoles(team, players) == 0;
    }

    private static int missingRoles(Team team, List<Player> players) {
        Map<String, Long> counts = players.stream()
                .filter(p -> p.getRole() != null)
                .collect(Collectors.groupingBy(p -> p.getRole().getRoleId(), Collectors.counting()));
        int missing = 0;
        for (Role role : team.getRequiredRoles()) {
            String id = role.getRoleId();
            long available = counts.getOrDefault(id, 0L);
            if (available == 0) missing++;
            else counts.put(id, available - 1);
        }
        return missing;
    }
}
