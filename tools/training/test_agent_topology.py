"""Run with python -m unittest discover -s tools/training -p test_agent_topology.py."""
import unittest

from agent_topology import summarize


class AgentTopologyTest(unittest.TestCase):
    def test_separate_workflows_and_sources(self):
        result = summarize([
            "training|1|5000|wave1_SUPPLY|SUPPLY|601",
            "local|2|4000|wave2_SUPPLY|SUPPLY|502",
            "local|2|4000|wave1_ORDER|ORDER|500",
            "local|3|3000|wave1_SUPPLY|SUPPLY|607",
        ])
        self.assertEqual(result["counts"], {"training": {"SUPPLY": 1}, "local": {"SUPPLY": 2, "ORDER": 1}})
        self.assertEqual(len(result["examples"]), 2)
        self.assertEqual([c["wave"] for c in result["examples"][1]["calls"]], [1, 2])

    def test_followup_replay_does_not_replace_initial_quality(self):
        result = summarize([
            "local|1|6000|review|QUALITY|300",
            "local|1|6000|assist|EQUIPMENT|200",
            "local|1|6000|wave1_QUALITY|QUALITY|100",
        ])
        self.assertEqual([c["wave"] for c in result["examples"][0]["calls"]], [1, 4, 5])
        self.assertEqual(result["counts"]["local"], {"QUALITY": 1, "assist": 1, "review": 1})

    def test_unrecognized_events_do_not_animate(self):
        result = summarize(["other|1|6000|wave1_QUALITY|QUALITY|1", "training|1|6000|assist|EQUIPMENT|2",
                            "local|2|4000|wave1_SUPPLY|QUALITY|3", "local|3|2000|wave1_UNKNOWN|UNKNOWN|4"])
        self.assertEqual(result, {"counts": {}, "examples": []})
