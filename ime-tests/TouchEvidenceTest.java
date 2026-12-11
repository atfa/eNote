package io.github.atfa.lazytype;

/** Touch evidence must promote the neighbour the finger leaned towards, and only that. */
public final class TouchEvidenceTest {
    public static void main(String[] args) {
        TouchEvidence evidence = new TouchEvidence();

        // A press squarely on the key centre says nothing: no promotion for anyone.
        evidence.record(0, 0f, 0f);
        for (char key = 'a'; key <= 'z'; key++) {
            if (evidence.cost(0, 'w', key) != 0)
                throw new AssertionError("centred press must not promote " + key);
        }

        // Still nearer the typed key than its neighbour: still nothing.
        evidence.record(0, 0.45f, 0f);
        if (evidence.cost(0, 'w', 'e') != 0)
            throw new AssertionError("a press inside the key must not promote the neighbour");

        // Past the midpoint towards "e": "e" is promoted, and only "e".
        evidence.record(0, 0.7f, 0f);
        if (evidence.cost(0, 'w', 'e') >= 0)
            throw new AssertionError("a press leaning to e must promote e");
        if (evidence.cost(0, 'q', 'e') != 0 || evidence.cost(0, 'w', 'q') != 0)
            throw new AssertionError("evidence must not promote keys the finger did not reach");

        // One-sided by construction: the typed letter never pays a penalty.
        for (char key = 'a'; key <= 'z'; key++) {
            if (evidence.cost(0, key, key) != 0)
                throw new AssertionError("a letter must never be penalised against itself");
        }

        // Diagonal presses count, and a stronger lean scores higher.
        evidence.record(0, 0.75f, -0.5f);
        int diagonal = evidence.cost(0, 'w', 'e');
        evidence.record(0, 0.55f, 0f);
        int shallow = evidence.cost(0, 'w', 'e');
        if (diagonal >= shallow)
            throw new AssertionError("a deeper lean must promote more: " + diagonal + " vs " + shallow);

        // Positions stay aligned through appends and prefix commits.
        evidence.clear();
        evidence.record(0, 0.7f, 0f);
        evidence.record(1, 0f, 0f);
        evidence.record(2, 0.7f, 0f);
        evidence.dropFront(1);
        if (evidence.cost(0, 'w', 'e') != 0)
            throw new AssertionError("dropFront must shift the evidence, not keep the old first entry");
        if (evidence.cost(1, 'w', 'e') >= 0)
            throw new AssertionError("the promoted entry must survive the shift");

        evidence.truncate(1);
        if (evidence.cost(1, 'w', 'e') != 0 || evidence.cost(0, 'w', 'e') != 0)
            throw new AssertionError("truncate must drop the tail");

        // An empty or absent position never invents evidence.
        evidence.clear();
        if (evidence.cost(0, 'w', 'e') != 0 || !evidence.isEmpty())
            throw new AssertionError("cleared evidence must be inert");
        System.out.println("TouchEvidence tests passed");
    }
}