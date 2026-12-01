package lv.lu.eztf.dn.combopt.matchmaking.ortools;

import com.google.ortools.Loader;
import com.google.ortools.sat.*;
import lv.lu.eztf.dn.combopt.matchmaking.domain.*;

import lv.lu.eztf.dn.combopt.matchmaking.simulation.MatchmakingPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

/** CP-SAT matchmaking: complete feasible matches or WAIT. */
public class CpSatPolicy implements MatchmakingPolicy {

    private static final Logger log = LoggerFactory.getLogger(CpSatPolicy.class);

    static { Loader.loadNativeLibraries(); }

    private final double maxTimeSeconds;

    public CpSatPolicy(double maxTimeSeconds) {
        this.maxTimeSeconds = maxTimeSeconds;
    }

    @Override
    public Game match(Game game) {
        List<Player> players = game.getPlayerList();
        List<Team> teams = game.getTeamList();
        int n = players.size(), tCount = teams.size();

        MatchmakingConfig config = game.getConfig();

        CpModel model = new CpModel();
        // decision var x - team assignment to players!
        BoolVar[][] x = new BoolVar[n][tCount];
        LinearExprBuilder cost = LinearExpr.newBuilder();

        // x[p][t] = 1 when player p is assigned to team t.
        for (int p = 0; p < n; p++) {
            Player player = players.get(p);
            long wait = player.getWaitingTime();
            long reference = config.getWaitingReference();
            long numerator = Math.multiplyExact(config.getWaitingPenalyAtReference().longValue(),
                    Math.multiplyExact(wait, wait));
            long waitPenalty = Math.ceilDiv(numerator, reference * reference);
            cost.add(waitPenalty); // Constant term of W_p * (1 - sum(x[p][t])).
            for (int t = 0; t < tCount; t++) {
                x[p][t] = model.newBoolVar("p" + p + "_t" + t);
                // Avoiding this penalty when assigned is equivalent to penalizing WAIT.
                cost.addTerm(x[p][t], -waitPenalty);
            }
            model.addAtMostOne(x[p]);
        }

        // Mandatory party members must all have the same assignment (including WAIT).
        Map<String, List<Integer>> parties = new HashMap<>();
        for (int p = 0; p < n; p++) {
            Party party = players.get(p).getParty();
            if (party != null && Boolean.TRUE.equals(party.getMandatory())) {
                parties.computeIfAbsent(party.getPartyId(), k -> new ArrayList<>()).add(p);
            }
        }
        for (List<Integer> members : parties.values()) {
            int first = members.getFirst();
            for (int p : members.subList(1, members.size())) {
                for (int t = 0; t < tCount; t++) {
                    model.addEquality(x[first][t], x[p][t]);
                }
            }
        }

        long maxRating = players.stream().mapToLong(p -> Math.abs((long) p.getRating()))
                .max().orElse(0);

        // Each opposing pair is either fully launched or completely empty.
        for (int t = 0; t < tCount; t += 2) {
            Team a = teams.get(t), b = teams.get(t + 1);

            long sa = a.getNrOfPlayers(), sb = b.getNrOfPlayers();
            BoolVar launched = model.newBoolVar("match" + t / 2);

            for (int teamIndex : new int[]{t, t + 1}) {
                Team team = teams.get(teamIndex);
                LinearExprBuilder count = LinearExpr.newBuilder();
                for (int p = 0; p < n; p++) count.add(x[p][teamIndex]);
                model.addEquality(count, LinearExpr.term(launched, team.getNrOfPlayers()));

                // Required roles are a multiset: e.g. 2 x HEALER is allowed.
                Map<String, Long> required = team.getRequiredRoles().stream()
                        .collect(Collectors.groupingBy(Role::getRoleId, Collectors.counting()));
                for (var entry : required.entrySet()) {
                    LinearExprBuilder available = LinearExpr.newBuilder();
                    for (int p = 0; p < n; p++) {
                        Role role = players.get(p).getRole();
                        if (role != null && entry.getKey().equals(role.getRoleId())) {
                            available.add(x[p][teamIndex]);
                        }
                    }
                    model.addGreaterOrEqual(available, LinearExpr.term(launched, entry.getValue()));
                }
            }

            // rating gap = |avg(A)-avg(B)|, kept as exact integer arithmetic.
            LinearExprBuilder difference = LinearExpr.newBuilder();
            for (int p = 0; p < n; p++) {
                long rating = players.get(p).getRating();
                difference.addTerm(x[p][t], sb * rating);
                difference.addTerm(x[p][t + 1], -sa * rating);
            }
            long maxDifference = 2L * sa * sb * maxRating;
            IntVar signedDifference = model.newIntVar(-maxDifference, maxDifference, "diff" + t / 2);
            model.addEquality(signedDifference, difference);
            IntVar absoluteDifference = model.newIntVar(0, maxDifference, "gap" + t / 2);
            model.addAbsEquality(absoluteDifference, signedDifference);

            long denominator = (long) config.getRatingDiffReference() * sa * sb;
            long multiplier = config.getRatingDiffPenaltyAtReference();
            IntVar ratingCost = model.newIntVar(0,
                    Math.ceilDiv(Math.multiplyExact(maxDifference, multiplier), denominator),
                    "ratingCost" + t / 2);
            // ceil(multiplier * |avg(A)-avg(B)| / ratingDiffReference)
            model.addDivisionEquality(ratingCost,
                    LinearExpr.affine(absoluteDifference, multiplier, denominator - 1),
                    model.newConstant(denominator));
            cost.add(ratingCost);
        }

        model.minimize(cost);
        CpSolver solver = new CpSolver();
        solver.getParameters().setMaxTimeInSeconds(maxTimeSeconds);
        solver.getParameters().setNumWorkers(1); // Single worker for comparisons.
        solver.getParameters().setRandomSeed(42);
        CpSolverStatus status = solver.solve(model);
        if (status != CpSolverStatus.FEASIBLE && status != CpSolverStatus.OPTIMAL) {
            if (status != CpSolverStatus.UNKNOWN) {
                throw new IllegalStateException("CP-SAT: " + status + ": " + model.validate());
            }
            log.debug("CP-SAT: no solution found within time limit; WAIT");
            players.forEach(p -> p.setAssignedTeam(null));
            teams.forEach(t -> t.getPlayers().clear());
            return game;
        }

        log.debug("CP-SAT: {}, objective={}, bound={}",
                status, solver.objectiveValue(), solver.bestObjectiveBound());

        // Transfer the solution back into the existing domain objects.
        for (Team team : teams) team.getPlayers().clear();
        for (int p = 0; p < n; p++) {
            Player player = players.get(p);
            player.setAssignedTeam(null);
            for (int t = 0; t < tCount; t++) {
                if (solver.booleanValue(x[p][t])) {
                    player.setAssignedTeam(teams.get(t));
                    teams.get(t).getPlayers().add(player);
                    break;
                }
            }
        }
        return game;
    }
}
