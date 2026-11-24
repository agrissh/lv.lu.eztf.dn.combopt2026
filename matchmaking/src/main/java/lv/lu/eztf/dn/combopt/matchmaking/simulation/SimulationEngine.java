package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import lv.lu.eztf.dn.combopt.matchmaking.domain.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

/** A small, synchronous, virtual-time matchmaking simulation. */
public class SimulationEngine {

    public record PlayerStat(
            String playerId,
            String teamId,
            long matchedAt,
            long waitSeconds,
            String role,
            String partyId,
            int partySize
    ) {}

    public record TeamStat(
            String teamId,
            String opponentId,
            long matchedAt,
            double averageRating,
            int playerCount,
            List<String> requiredRoles
    ) {}

    private final MatchmakingPolicy policy;
    private final int teamSize;
    private final int decisionIntervalSeconds;
    private final double partyProbability;
    private final Random random;
    private final List<Role> roles = List.of(new Role("TANK"), new Role("HEALER"), new Role("ATTACKER"));
    private final List<Player> queue = new ArrayList<>();
    private final Map<String, Long> arrivalTimes = new HashMap<>(); // Millisecond timestamps
    private final Map<String, Integer> partySizes = new HashMap<>();
    private final List<PlayerStat> playerStats = new ArrayList<>();
    private final List<TeamStat> teamStats = new ArrayList<>();
    private int nextPlayerId = 1, nextPartyId = 1;
    private long timeMillis = 0, lastOptimizationMillis = 0, nextArrivalMillis = -1;

    private static final Logger log =
            LoggerFactory.getLogger(SimulationEngine.class);

    public SimulationEngine(MatchmakingPolicy policy, int teamSize, int decisionIntervalSeconds,
                            double partyProbability, long seed) {
        this.policy = Objects.requireNonNull(policy);
        this.teamSize = teamSize;
        this.decisionIntervalSeconds = decisionIntervalSeconds;
        this.partyProbability = partyProbability;
        this.random = new Random(seed);
    }

    private void addGroup(int size, boolean isParty) {
        Party party = isParty
                ? new Party("Prt" + nextPartyId++, true)
                : null;

        if (party != null) {
            partySizes.put(party.getPartyId(), size);
        }
        for (int i = 0; i < size; i++) {
            int roll = random.nextInt(5); // 20% TANK, 20% HEALER, 60% ATTACKER
            Role role = roles.get(Math.min(roll, 2));
            Player player = new Player("P " + nextPlayerId++, random.nextInt(500, 2501),
                    null, 0, party, role);
            queue.add(player);
            arrivalTimes.put(player.getId(), timeMillis);
        }
    }

    /**
     * Simulate player arrivals and periodic matchmaking decisions.
     * meanArrivalSeconds is the mean time between arrival EVENTS (a party arrives together).
     */
    public void simulate(long durationSeconds, double meanArrivalSeconds) {
        long end = timeMillis + durationSeconds * 1000;
        long interval = decisionIntervalSeconds * 1000L;
        long nextDecision = (timeMillis / interval + 1) * interval;
        long nextArrival = nextArrivalMillis < 0
                ? timeMillis + arrivalDelayMillis(meanArrivalSeconds) : nextArrivalMillis;

        while (Math.min(nextArrival, nextDecision) <= end) {
            if (nextArrival <= nextDecision) {
                timeMillis = nextArrival;
                // One arrival event: either one player or a party of 2–3.
                boolean party = teamSize >= 2 && random.nextDouble() < partyProbability;
                addGroup(party ? Math.min(teamSize, 2 + random.nextInt(2)) : 1, party);
                nextArrival = timeMillis + arrivalDelayMillis(meanArrivalSeconds);
            } else {
                timeMillis = nextDecision;
                step();
                nextDecision += interval;
            }
        }
        timeMillis = end;
        nextArrivalMillis = nextArrival; // Continue the same arrival sequence on the next simulate() call.
    }

    private long arrivalDelayMillis(double meanSeconds) {
        // Exponentially distributed inter-arrival times (Poisson arrivals).
        return Math.max(1L, Math.round(-Math.log1p(-random.nextDouble()) * meanSeconds * 1000));
    }

    /** Make a matchmaking decision at the current virtual time (does not advance the clock). */
    public void step() {
        int teamCount = (queue.size() / (2 * teamSize)) * 2; // Only complete pairs of teams
        if (teamCount == 0) return;

        Game problem = createGame(teamCount, true);
        long start = System.nanoTime();
        Game solution = Objects.requireNonNull(policy.match(problem), "Policy returned null");
        lastOptimizationMillis = (System.nanoTime() - start) / 1_000_000;

        Map<String, List<Player>> assigned = solution.getPlayerList().stream()
                .filter(p -> p.getAssignedTeam() != null)
                .collect(Collectors.groupingBy(p -> p.getAssignedTeam().getId()));

        Set<String> matched = new HashSet<>();
        Set<String> visitedTeams = new HashSet<>();
        for (Team team : solution.getTeamList()) {
            Team opponent = team.getOpponent();
            if (opponent == null || !visitedTeams.add(team.getId())) continue;
            visitedTeams.add(opponent.getId());
            List<Player> left = assigned.getOrDefault(team.getId(), List.of());
            List<Player> right = assigned.getOrDefault(opponent.getId(), List.of());
            if (left.size() != teamSize || right.size() != teamSize) continue;
            if (left.stream().anyMatch(p -> !arrivalTimes.containsKey(p.getId())) ||
                    right.stream().anyMatch(p -> !arrivalTimes.containsKey(p.getId()))) continue;

            recordTeam(team, opponent, left);
            recordTeam(opponent, team, right);
            for (Player p : left) recordPlayer(p, team, matched);
            for (Player p : right) recordPlayer(p, opponent, matched);
        }
        queue.removeIf(p -> matched.contains(p.getId()));
        matched.forEach(arrivalTimes::remove);
    }

    private Game createGame(int teamCount, boolean ensureFeasibleRoles) {
        Game game = new Game();
        game.setName("At " + (timeMillis / 1000.0) + "s");
        game.setConfig(new MatchmakingConfig(100, 60, 1000, 2000));
        game.getRoleList().addAll(roles);

        queue.stream()
                .map(Player::getParty)
                .filter(Objects::nonNull)
                .distinct()
                .forEach(game.getPartyList()::add);

        // Randomize players to generate feasible role requirements.
        List<Player> shuffledPlayers = new ArrayList<>(queue);
        Collections.shuffle(shuffledPlayers, random);

        for (int i = 0; i < teamCount; i++) {
            Team team = new Team();
            team.setId("Team " + (i + 1));
            team.setNrOfPlayers(teamSize);

            // Random number of required roles: 1 .. teamSize
            int requiredCount = random.nextInt(1, teamSize + 1);

            for (int k = 0; k < requiredCount; k++) {
                Role role = ensureFeasibleRoles
                        ? shuffledPlayers.get(i * teamSize + k).getRole()
                        : roles.get(random.nextInt(roles.size()));

                team.getRequiredRoles().add(role);
            }

            game.getTeamList().add(team);
        }

        // Pair opponents.
        for (int i = 0; i < teamCount; i += 2) {
            Team a = game.getTeamList().get(i);
            Team b = game.getTeamList().get(i + 1);
            a.setOpponent(b);
            b.setOpponent(a);
        }

        // Create unassigned players.
        for (Player p : queue) {
            game.getPlayerList().add(new Player(
                    p.getId(),
                    p.getRating(),
                    null,
                    Math.toIntExact((timeMillis - arrivalTimes.get(p.getId())) / 1000),
                    p.getParty(),
                    p.getRole()
            ));
        }

        return game;
    }

    private void recordTeam(Team team, Team opponent, List<Player> players) {
        teamStats.add(new TeamStat(
                team.getId(),
                opponent.getId(),
                timeMillis / 1000,
                players.stream()
                        .mapToInt(Player::getRating)
                        .average().orElse(0),
                players.size(),
                team.getRequiredRoles().stream()
                        .map(Role::getRoleId)
                        .toList()
        ));
    }

    private void recordPlayer(Player player, Team team, Set<String> matched) {
        if (!matched.add(player.getId())) return;

        String partyId = player.getParty() == null
                ? null
                : player.getParty().getPartyId();

        playerStats.add(new PlayerStat(
                player.getId(),
                team.getId(),
                timeMillis / 1000,
                (timeMillis - arrivalTimes.get(player.getId())) / 1000,
                player.getRole() == null
                        ? null : player.getRole().getRoleId(),
                partyId,
                partyId == null ? 0 : partySizes.getOrDefault(partyId, 0)
        ));
    }

    public void printStats() {
        int matched = playerStats.size();
        int waiting = queue.size();
        int matches = teamStats.size() / 2;

        double avgWait = playerStats.stream()
                .mapToLong(PlayerStat::waitSeconds)
                .average().orElse(0);

        long maxWait = playerStats.stream()
                .mapToLong(PlayerStat::waitSeconds)
                .max().orElse(0);

        double avgPendingWait = queue.stream()
                .mapToLong(p -> (timeMillis - arrivalTimes.get(p.getId())) / 1000)
                .average().orElse(0);

        // Team statistics are recorded in opponent pairs.
        double avgRatingDiff = java.util.stream.IntStream
                .range(0, matches)
                .mapToDouble(i -> Math.abs(
                        teamStats.get(2 * i).averageRating()
                                - teamStats.get(2 * i + 1).averageRating()))
                .average().orElse(0);

        log.info("""

            ========== MATCHMAKING SIMULATION ==========
            Simulation time:       {} s
            Players generated:     {}
            Players matched:       {}
            Players waiting:       {}
            Matches created:       {}

            Average waiting time:  {} s
            Maximum waiting time:  {} s
            Avg. pending wait:     {} s
            Average rating gap:    {} MMR
            Last optimization:     {} ms
            ============================================
            """,
                getTimeSeconds(),
                matched + waiting,
                matched,
                waiting,
                matches,
                "%.1f".formatted(avgWait),
                maxWait,
                "%.1f".formatted(avgPendingWait),
                "%.1f".formatted(avgRatingDiff),
                lastOptimizationMillis
        );

        // Details of individual matches
        for (int i = 0; i < matches; i++) {
            TeamStat a = teamStats.get(2 * i);
            TeamStat b = teamStats.get(2 * i + 1);

            log.info("Match {} at {}s: {} ({}) vs {} ({}) | gap: {}",
                    i + 1, a.matchedAt(),
                    a.teamId(), "%.0f".formatted(a.averageRating()),
                    b.teamId(), "%.0f".formatted(b.averageRating()),
                    "%.0f".formatted(Math.abs(
                            a.averageRating() - b.averageRating())));
        }

        // Detailed player statistics
        if (log.isDebugEnabled()) {
            for (PlayerStat p : playerStats) {
                log.debug("Player {} -> {} | matched at {}s | waited {}s",
                        p.playerId(), p.teamId(),
                        p.matchedAt(), p.waitSeconds());
            }
        }
    }
    public long getTimeSeconds() { return timeMillis / 1000; }
    public long getTimeMillis() { return timeMillis; }
    public long getLastOptimizationMillis() { return lastOptimizationMillis; }
    public List<Player> getQueue() { return List.copyOf(queue); }
    public List<PlayerStat> getPlayerStats() { return List.copyOf(playerStats); }
    public List<TeamStat> getTeamStats() { return List.copyOf(teamStats); }
}
