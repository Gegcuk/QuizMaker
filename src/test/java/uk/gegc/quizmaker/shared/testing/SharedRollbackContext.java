package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.transaction.TestTransaction;

import static org.assertj.core.api.Assertions.assertThat;

/** Guard the four grouped suites without retaining anything across top-level classes. */
public final class SharedRollbackContext implements BeforeTestExecutionCallback {
    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(SharedRollbackContext.class);

    @Override
    public void beforeTestExecution(ExtensionContext context) {
        assertThat(TestTransaction.isActive()).as("test-managed transaction").isTrue();
        assertThat(TestTransaction.isFlaggedForRollback()).as("rollback after each case").isTrue();

        var suite = context;
        while (suite.getRequiredTestClass().getEnclosingClass() != null) {
            suite = suite.getParent().orElseThrow();
        }
        var current = SpringExtension.getApplicationContext(context);
        var first = suite.getStore(NAMESPACE).getOrComputeIfAbsent(
                ApplicationContext.class, key -> current, ApplicationContext.class);
        assertThat(current).as("all nested cases share the same Spring context").isSameAs(first);
    }
}
