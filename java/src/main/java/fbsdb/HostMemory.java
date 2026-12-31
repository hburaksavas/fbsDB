package fbsdb;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.VMOption;
import java.lang.management.ManagementFactory;

/**
 * Returns unused Java heap to Windows. The JVM sizes its heap by the memory of the computer and collects only when the
 * heap fills up, so one large object list left gigabytes reserved for the rest of the run. A JAR cannot carry JVM options,
 * but these can be changed while it runs. There is no upper limit, so a large export still gets what it needs.
 */
final class HostMemory {
    private HostMemory(){}
    static void returnUnused() {
        try {
            var vm=ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            // The lower ratio first: it may never exceed the upper one.
            set(vm,"MinHeapFreeRatio","10");set(vm,"MaxHeapFreeRatio","30");
            // Collects after this many milliseconds without a collection; the heap shrinks with it.
            set(vm,"G1PeriodicGCInterval","15000");
        }catch(RuntimeException|LinkageError unsupported){/* Another JVM keeps its own sizing. */}
    }
    /** An option given on the command line stays as it is. */
    private static void set(HotSpotDiagnosticMXBean vm,String name,String value) {
        try{if(vm.getVMOption(name).getOrigin()==VMOption.Origin.DEFAULT)vm.setVMOption(name,value);}
        catch(IllegalArgumentException unsupported){/* Not every collector has every option. */}
    }
}
