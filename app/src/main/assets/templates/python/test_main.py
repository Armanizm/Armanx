import unittest

from main import greet, to_persian_digits


class MainTest(unittest.TestCase):
    def test_digits(self):
        self.assertEqual(to_persian_digits(2025), "۲۰۲۵")

    def test_greet(self):
        self.assertEqual(greet("مریم", 2), ["۱. سلام مریم!", "۲. سلام مریم!"])

    def test_default_name(self):
        self.assertEqual(greet(""), ["۱. سلام دوست من!"])


if __name__ == "__main__":
    unittest.main()
