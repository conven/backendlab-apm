package demo;

/** 연결이 느린 DB 흉내 */
public class SlowDriver implements java.sql.Driver {
    public java.sql.Connection connect(String url, java.util.Properties info) {
        try { Thread.sleep(20); } catch (InterruptedException ignored) { }
        return null;
    }
    public boolean acceptsURL(String url) { return true; }
    public java.sql.DriverPropertyInfo[] getPropertyInfo(String url, java.util.Properties info) { return new java.sql.DriverPropertyInfo[0]; }
    public int getMajorVersion() { return 1; }
    public int getMinorVersion() { return 0; }
    public boolean jdbcCompliant() { return false; }
    public java.util.logging.Logger getParentLogger() { return null; }
}
