import tempfile
import unittest
from pathlib import Path
from run_parallel import select_tests


class Milestones(unittest.TestCase):
    def test_isolated_preset_requires_compiled_fixtures(self):
        names = ["HomeChestFullDiamondArmorGameTest", "NetherSafeHomeReturnGameTest",
                 "CraftThreeTntCombatGameTest"]
        registered = ["dev.mcaicore.fabric.OtherGameTest"]
        with tempfile.TemporaryDirectory() as folder:
            def select(preset):
                return select_tests(registered, [folder], None, None, None, preset)
            with self.assertRaises(ValueError):
                select("milestones")
            root = Path(folder, "dev/mcaicore/fabric")
            root.mkdir(parents=True)
            for name in names:
                (root / (name + ".class")).touch()
            self.assertEqual(select("fast"), registered)
            self.assertEqual(select("all"), registered)
            self.assertEqual(select("milestones"), ["dev.mcaicore.fabric." + n for n in names])
