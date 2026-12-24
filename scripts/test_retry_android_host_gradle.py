import unittest
from unittest.mock import Mock, patch

import retry_android_host_gradle as retry


class RetryAndroidHostGradleTest(unittest.TestCase):
    def setUp(self):
        self.rate_limit = [
            "   > Could not resolve all artifacts for configuration 'classpath'.",
            "      > Could not GET 'https://repo.maven.apache.org/maven2/group/module/1/module-1.pom'.",
            "         > Received status code 429 from server: Too Many Requests",
        ]

    def test_only_maven_central_classpath_failure_before_tests_matches(self):
        self.assertTrue(retry.is_dependency_rate_limit(self.rate_limit, False))
        self.assertFalse(retry.is_dependency_rate_limit(self.rate_limit, True))
        self.assertFalse(retry.is_dependency_rate_limit(self.rate_limit[1:], False))
        self.assertFalse(retry.is_dependency_rate_limit(self.rate_limit + ["Execution failed for task :feature:testAndroidHostTest"], False))
        self.assertFalse(
            retry.is_dependency_rate_limit(
                [line.replace("repo.maven.apache.org", "example.org") for line in self.rate_limit], False
            )
        )
        self.assertFalse(
            retry.is_dependency_rate_limit(
                [line.replace("429 from server: Too Many Requests", "502 from server: Bad Gateway") for line in self.rate_limit], False
            )
        )

    @patch("builtins.print")
    @patch("retry_android_host_gradle.subprocess.Popen")
    def test_runner_does_not_retry_once_host_test_task_started(self, popen, ignored_print):
        process = popen.return_value.__enter__.return_value
        process.wait.return_value = 1
        process.stdout = iter(self.rate_limit)
        self.assertEqual((1, True), retry.run_once())
        self.assertEqual(retry.COMMAND, popen.call_args.args[0])

        process.stdout = iter(["> Task :actron-statechart:testAndroidHostTest\n", *self.rate_limit])
        self.assertEqual((1, False), retry.run_once())

    @patch("builtins.print")
    def test_retry_uses_the_second_result_and_never_tries_a_third_time(self, ignored_print):
        for result in ((0, False), (1, True), (2, False)):
            with self.subTest(result=result):
                attempt = Mock(side_effect=[(1, True), result])
                sleep = Mock()
                self.assertEqual(result[0], retry.main(attempt, sleep))
                self.assertEqual(2, attempt.call_count)
                sleep.assert_called_once_with(retry.RETRY_DELAY_SECONDS)

    def test_ordinary_failure_and_interruption_are_not_retried(self):
        for status, expected in ((0, 0), (1, 1), (-15, 143)):
            with self.subTest(status=status):
                attempt = Mock(return_value=(status, False))
                sleep = Mock()
                self.assertEqual(expected, retry.main(attempt, sleep))
                attempt.assert_called_once_with()
                sleep.assert_not_called()


if __name__ == "__main__":
    unittest.main()
