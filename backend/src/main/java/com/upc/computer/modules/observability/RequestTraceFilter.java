package com.upc.computer.modules.observability;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/** Correlates dispatches without logging headers, query strings or bodies. */
public class RequestTraceFilter extends OncePerRequestFilter {
    private static final Logger LOG=LoggerFactory.getLogger(RequestTraceFilter.class);
    private static final String TRACE_ATTRIBUTE=RequestTraceFilter.class.getName()+".trace";
    private final String instance;
    private RequestMetrics metrics;
    void setMetrics(RequestMetrics metrics){this.metrics=metrics;}
    public RequestTraceFilter(String instance) {this.instance=instance.replaceAll("[^a-zA-Z0-9_.-]","_");}
    @Override protected boolean shouldNotFilterAsyncDispatch(){return false;}
    @Override protected boolean shouldNotFilterErrorDispatch(){return false;}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException {
        String trace=(String)request.getAttribute(TRACE_ATTRIBUTE);
        if(trace==null){
            String incoming=request.getHeader("X-Trace-Id");
            trace=incoming!=null&&incoming.matches("[0-9a-f]{32}")?incoming:UUID.randomUUID().toString().replace("-","");
            request.setAttribute(TRACE_ATTRIBUTE,trace);
        }
        String previous=MDC.get("traceId");MDC.put("traceId",trace);
        response.setHeader("X-Trace-Id",trace);response.setHeader("X-MES-Instance",instance);
        long start=System.nanoTime();boolean failed=false;
        if(metrics!=null&&request.getAttribute("mes.metrics.start")==null)request.setAttribute("mes.metrics.start",start);
        try{chain.doFilter(request,response);}
        catch(IOException|ServletException|RuntimeException error){failed=true;throw error;}
        finally{
            if(metrics!=null&&!request.isAsyncStarted()&&request.getAttribute("mes.metrics.recorded")==null){request.setAttribute("mes.metrics.recorded",true);Object business=request.getAttribute("mes.business.code");int code=failed?500:business instanceof Number n?n.intValue():response.getStatus();metrics.record(request.getRequestURI(),code,System.nanoTime()-(Long)request.getAttribute("mes.metrics.start"));}
            String path=request.getRequestURI().replaceAll("[\\r\\n\\t]","_");
            Object outcome=request.getAttribute("mes.business.code");
            int business=failed?500:outcome instanceof Number n?n.intValue():response.getStatus();
            String dbId=response.getHeader("X-MES-DB-Server-Id");
            LOG.info("http method={} path={} status={} elapsedMs={} instance={} businessCode={} dbServerId={} forcedPrimary={} atMs={}",
                    request.getMethod(),path.substring(0,Math.min(180,path.length())),failed?500:response.getStatus(),
                    (System.nanoTime()-start)/1_000_000,instance,business,dbId!=null&&dbId.matches("[0-9]{1,10}")?dbId:"-",
                    "true".equals(request.getHeader("X-MES-Primary")),System.currentTimeMillis());
            if(!request.isAsyncStarted() && request.getAttribute("mes.teaching.done")==null){
                request.setAttribute("mes.teaching.done",Boolean.TRUE);
                TeachingLog.request(path, instance, business, start,
                        Boolean.TRUE.equals(request.getAttribute("mes.session.verified")),
                        "true".equalsIgnoreCase(request.getHeader("X-MES-Primary")));
            }
            if(previous==null)MDC.remove("traceId");else MDC.put("traceId",previous);
        }
    }
}
