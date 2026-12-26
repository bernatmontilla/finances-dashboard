package finances.data;

import static finances.data.VisitMemory.once;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** An answer is remembered within one visit only, and not after anything was written in it. */
class VisitMemoryTest {

    private final AtomicInteger reads = new AtomicInteger();
    private final Supplier<Integer> read = reads::incrementAndGet;

    @AfterEach
    void end() {
        VisitMemory.end();
    }

    @Test
    void nothingIsRememberedOutsideAVisit() {
        assertThat(once(read, this, "count")).isEqualTo(1);
        assertThat(once(read, this, "count")).isEqualTo(2);
    }

    @Test
    void theSameQuestionIsReadOnceInAVisitAndAnotherOneIsNotTheSame() {
        VisitMemory.begin();
        assertThat(once(read, this, "count", 1L)).isEqualTo(1);
        assertThat(once(read, this, "count", 1L)).isEqualTo(1);
        assertThat(once(read, this, "count", 2L)).isEqualTo(2);
        assertThat(once(read, this, "count", null, 1L)).isEqualTo(3);
        assertThat(once(read, new Object(), "count", 1L)).isEqualTo(4);
    }

    @Test
    void theNextVisitReadsAgain() {
        VisitMemory.begin();
        once(read, this, "count");
        VisitMemory.end();
        assertThat(once(read, this, "count")).isEqualTo(2);
        VisitMemory.begin();
        assertThat(once(read, this, "count")).isEqualTo(3);
    }

    @Test
    void aQuestionMayAskOthersWhileItIsAnswered() {
        VisitMemory.begin();
        Supplier<Integer> outer = () -> once(read, this, "inner") + once(read, this, "inner");
        assertThat(once(outer, this, "outer")).isEqualTo(2);
        assertThat(once(outer, this, "outer")).isEqualTo(2);
        assertThat(reads).hasValue(1);
    }

    @Test
    void aFailedReadIsNotRemembered() {
        VisitMemory.begin();
        assertThatThrownBy(() -> once(() -> {
            throw new IllegalStateException("not now");
        }, this, "count")).isInstanceOf(IllegalStateException.class);
        assertThat(once(read, this, "count")).isEqualTo(1);
    }

    @Test
    void readingLeavesTheMemoryOn() {
        VisitMemory.begin();
        once(read, this, "count");
        VisitMemory.statement("select 1");
        VisitMemory.statement("\n   SELECT deleted from item");
        VisitMemory.statement("with days as (select 1) select * from days");
        assertThat(once(read, this, "count")).isEqualTo(1);
    }

    @Test
    void afterAWriteEverythingIsReadAgainForTheRestOfTheVisit() {
        for (String write : new String[] {"insert into item values (1)", " update item set name = ''", "delete from item", "replace into item values (1)",
                "WITH old as (select 1) DELETE from item", "pragma foreign_keys = off", "create table other (id)", null}) {
            VisitMemory.begin();
            int first = once(read, this, "count");
            VisitMemory.statement(write);
            assertThat(once(read, this, "count")).as(write).isEqualTo(first + 1);
            assertThat(once(read, this, "count")).as(write).isEqualTo(first + 2);
            VisitMemory.end();
        }
    }

    @Test
    void whatIsReadAroundAWriteIsNotRemembered() {
        VisitMemory.begin();
        once(() -> {
            VisitMemory.statement("update item set name = ''");
            return reads.incrementAndGet();
        }, this, "count");
        assertThat(once(read, this, "count")).isEqualTo(2);
    }

    @Test
    void anotherThreadHasNoPartInIt() throws InterruptedException {
        VisitMemory.begin();
        once(read, this, "count");
        AtomicInteger other = new AtomicInteger();
        Thread thread = new Thread(() -> other.set(once(read, this, "count")));
        thread.start();
        thread.join();
        assertThat(other).hasValue(2);
    }
}
