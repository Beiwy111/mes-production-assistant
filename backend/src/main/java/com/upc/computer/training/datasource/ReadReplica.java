package com.upc.computer.training.datasource;
import java.lang.annotation.*;
import org.springframework.transaction.annotation.Isolation;
@Retention(RetentionPolicy.RUNTIME) @Target(ElementType.METHOD)
public @interface ReadReplica {
    boolean retryOnDisconnect() default false;
    Isolation isolation() default Isolation.DEFAULT;
}
