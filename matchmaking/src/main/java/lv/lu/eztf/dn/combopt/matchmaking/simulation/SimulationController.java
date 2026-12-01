package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import ai.timefold.solver.core.api.solver.SolverFactory;
import lv.lu.eztf.dn.combopt.matchmaking.domain.Game;
import lv.lu.eztf.dn.combopt.matchmaking.ortools.CpSatPolicy;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

@RestController
@RequestMapping("/simulations")
public class SimulationController {

    private final SolverFactory<Game> solverFactory;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    public SimulationController(SolverFactory<Game> solverFactory) {
        this.solverFactory = solverFactory;
    }

    public record Config(String policy, int teamSize, int decisionIntervalSeconds,
                         double partyProbability, long seed, long durationSeconds,
                         double meanArrivalSeconds) {}

    public record Stats(long timeSeconds, int matchedPlayers, int waitingPlayers,
                        int matches, double averageWaitSeconds, double averageRatingGap,
                        long lastOptimizationMillis,
                        List<SimulationEngine.PlayerStat> players,
                        List<SimulationEngine.TeamStat> teams) {}

    public record Summary(String id, String policy, String status) {}
    public record Result(String id, Config config, String status, Stats stats, String error) {}

    private static class Run {
        final String id = UUID.randomUUID().toString();
        final Config config;
        volatile String status = "RUNNING";
        volatile Stats stats;
        volatile String error;

        Run(Config config) { this.config = config; }
        Result result() { return new Result(id, config, status, stats, error); }
    }

    @GetMapping
    public List<Summary> list() {
        return runs.values().stream()
                .map(r -> new Summary(r.id, r.config.policy(), r.status))
                .toList();
    }

    @GetMapping("/{id}")
    public Result get(@PathVariable String id) {
        Run run = runs.get(id);
        if (run == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return run.result();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Result launch(@RequestBody Config config) {
        if (config == null || config.policy() == null
                || !(config.policy().equalsIgnoreCase("fifo")
                    || config.policy().equalsIgnoreCase("timefold")
                    || config.policy().equalsIgnoreCase("wait-timefold")
                    || config.policy().equalsIgnoreCase("first-fit")
                    || config.policy().equalsIgnoreCase("cp-sat"))
                || config.teamSize() < 1 || config.decisionIntervalSeconds() < 1
                || config.durationSeconds() < 1
                || !Double.isFinite(config.meanArrivalSeconds()) || config.meanArrivalSeconds() <= 0
                || !Double.isFinite(config.partyProbability())
                || config.partyProbability() < 0 || config.partyProbability() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid simulation parameters");
        }

        Run run = new Run(config);
        runs.put(run.id, run);

        Thread.startVirtualThread(() -> {
            try {
                MatchmakingPolicy policy = switch (config.policy().toLowerCase()) {
                    case "fifo" -> new FifoPolicy();
                    case "timefold" -> new TimefoldPolicy(solverFactory);
                    case "wait-timefold" -> new WaitTimefoldPolicy(solverFactory);
                    case "first-fit" -> new FirstFitPolicy();
                    case "cp-sat" -> new CpSatPolicy(0.5);
                    default -> throw new IllegalArgumentException("Unknown policy");
                };

                var engine = new SimulationEngine(policy, config.teamSize(),
                        config.decisionIntervalSeconds(), config.partyProbability(), config.seed());
                engine.simulate(config.durationSeconds(), config.meanArrivalSeconds());

                run.stats = stats(engine);
                run.status = "FINISHED";
            } catch (Exception | LinkageError e) {
                run.error = e.getMessage();
                run.status = "FAILED";
            }
        });

        return run.result();
    }

    private static Stats stats(SimulationEngine engine) {
        var players = engine.getPlayerStats();
        var teams = engine.getTeamStats();

        double averageWait = players.stream()
                .mapToLong(SimulationEngine.PlayerStat::waitSeconds)
                .average().orElse(0);
        double averageGap = IntStream.range(0, teams.size() / 2)
                .mapToDouble(i -> Math.abs(teams.get(2 * i).averageRating()
                        - teams.get(2 * i + 1).averageRating()))
                .average().orElse(0);

        return new Stats(engine.getTimeSeconds(), players.size(), engine.getQueue().size(),
                teams.size() / 2, averageWait, averageGap,
                engine.getLastOptimizationMillis(), players, teams);
    }
}
