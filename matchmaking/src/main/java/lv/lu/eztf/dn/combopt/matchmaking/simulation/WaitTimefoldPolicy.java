package lv.lu.eztf.dn.combopt.matchmaking.simulation;

import ai.timefold.solver.core.api.score.HardSoftScore;
import ai.timefold.solver.core.api.solver.ScoreAnalysisFetchPolicy;
import ai.timefold.solver.core.api.solver.SolutionManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import lv.lu.eztf.dn.combopt.matchmaking.domain.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/** Reject complete matchups affected by hard constraint violations. */
public class WaitTimefoldPolicy implements MatchmakingPolicy {

    private static final Logger log = LoggerFactory.getLogger(WaitTimefoldPolicy.class);

    private final TimefoldPolicy timefold;
    private final SolutionManager<Game, HardSoftScore> solutionManager;

    public WaitTimefoldPolicy(SolverFactory<Game> solverFactory) {
        this.timefold = new TimefoldPolicy(solverFactory);
        this.solutionManager = SolutionManager.create(solverFactory);
    }

    @Override
    public Game match(Game game) {
        Game solution = timefold.match(game);
        var analysis = solutionManager.analyze(solution, ScoreAnalysisFetchPolicy.FETCH_ALL);
        if (analysis.score().hardScore() == 0) return solution;

        Set<String> rejected = new HashSet<>();
        boolean unidentified = false;

        for (var indictments : analysis.indictmentMap().values()) {
            for (var indictment : indictments) {
                if (indictment.score().hardScore() >= 0) continue;

                Object indictee = indictment.indictee();
                if (indictee instanceof Team team) {
                    rejected.add(team.getId());
                } else if (indictee instanceof Player player) {
                    if (player.getAssignedTeam() != null) {
                        rejected.add(player.getAssignedTeam().getId());
                    } else {
                        unidentified = true;
                    }
                } else if (indictee instanceof Party party) {
                    boolean found = false;
                    for (Player player : solution.getPlayerList()) {
                        if (player.getParty() != null
                                && party.getPartyId().equals(player.getParty().getPartyId())
                                && player.getAssignedTeam() != null) {
                            rejected.add(player.getAssignedTeam().getId());
                            found = true;
                        }
                    }
                    if (!found) unidentified = true;
                } else {
                    unidentified = true;
                }
            }
        }

        // If we cannot locate a hard violation, reject all proposed matches.
        //if (unidentified || rejected.isEmpty()) {
        //    log.warn("Hard violations could not all be attributed to teams; rejecting all matches.");
        //    solution.getTeamList().forEach(team -> rejected.add(team.getId()));
        //}

        // A match consists of both opposing teams: reject the whole pair.
        for (Team team : solution.getTeamList()) {
            if (rejected.contains(team.getId()) && team.getOpponent() != null) {
                rejected.add(team.getOpponent().getId());
            }
        }

        int rejectedPlayers = 0;
        for (Player player : solution.getPlayerList()) {
            if (player.getAssignedTeam() != null
                    && rejected.contains(player.getAssignedTeam().getId())) {
                player.setAssignedTeam(null);
                rejectedPlayers++;
            }
        }

        log.info("WaitTimefold: hard score {}, rejected {} teams and {} players",
                analysis.score().hardScore(), rejected.size(), rejectedPlayers);

        // Refresh shadow variables and score after changing assignments.
        solutionManager.update(solution);
        return solution;
    }
}
