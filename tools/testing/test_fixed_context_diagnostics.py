import unittest

from fixed_context_diagnostics import fixed_plan


class FixedContextPlanTest(unittest.TestCase):
    def test_same_plan_for_reverse_input_and_only_one_assignment_per_class(self):
        classes = [f"example.Suite{index}" for index in range(12)]
        weights = {name: (index % 3) + 1 for index, name in enumerate(classes)}
        plan = fixed_plan(classes, weights)
        self.assertEqual(plan, fixed_plan(list(reversed(classes)), weights))
        self.assertCountEqual(classes, sum(plan, []))
        self.assertEqual([sorted(shard) for shard in plan], plan)
        self.assertTrue(all(plan))

    def test_incomplete_or_duplicate_inventory_fails_before_maven(self):
        classes = ["A", "B", "C", "D"]
        for invalid in (classes + ["A"], classes + ["E"], classes[:3]):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                fixed_plan(invalid, {name: 1 for name in classes})


if __name__ == "__main__":
    unittest.main()
