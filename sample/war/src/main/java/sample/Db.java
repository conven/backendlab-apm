package sample;

import org.apache.ibatis.io.Resources;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;

import java.sql.Statement;

/** 시험용 H2 메모리 DB + MyBatis 3.2.8 */
public final class Db {
    private static SqlSessionFactory factory;

    private Db() {
    }

    /** H2 에서 SQL 로 부르는 지연 함수 (느린 SQL 시험용) */
    public static void sleep(int ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    static synchronized SqlSessionFactory factory() throws Exception {
        if (factory == null) {
            SqlSessionFactory f = new SqlSessionFactoryBuilder().build(Resources.getResourceAsStream("sample/mybatis-config.xml"));
            try (SqlSession s = f.openSession(true); Statement st = s.getConnection().createStatement()) {
                st.execute("CREATE ALIAS IF NOT EXISTS SLEEP FOR \"sample.Db.sleep\"");
                st.execute("CREATE TABLE IF NOT EXISTS item(id INT PRIMARY KEY, name VARCHAR(50), price INT)");
                st.execute("MERGE INTO item KEY(id) VALUES (1,'apple',100),(2,'banana',200),(3,'cherry',300),"
                        + "(4,'grape',400),(5,'melon',500),(6,'peach',600),(7,'pear',700),(8,'plum',800)");
            }
            factory = f;
        }
        return factory;
    }
}
