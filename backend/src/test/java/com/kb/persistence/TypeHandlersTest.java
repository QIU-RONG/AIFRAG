package com.kb.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.persistence.typehandler.JsonNodeTypeHandler;
import com.kb.persistence.typehandler.PgVectorTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TypeHandlersTest {

    @Test
    void vectorLiteralRoundTrip() {
        float[] vector = {1.5f, -0.25f, 3f};
        String literal = PgVectorTypeHandler.toLiteral(vector);
        assertThat(literal).isEqualTo("[1.5,-0.25,3.0]");
        assertThat(PgVectorTypeHandler.fromLiteral(literal)).containsExactly(vector);
        assertThat(PgVectorTypeHandler.fromLiteral(null)).isNull();
    }

    @Test
    void jsonbHandlerUsesOtherJdbcTypeAndParsesPgObjectLikeValue() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode node = mapper.readTree("{\"headingPath\":[\"A\"],\"chunkType\":\"child\"}");
        PreparedStatement ps = mock(PreparedStatement.class);
        new JsonNodeTypeHandler().setNonNullParameter(ps, 1, node, JdbcType.OTHER);
        verify(ps).setObject(eq(1), eq(node.toString()), eq(Types.OTHER));

        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("metadata")).thenReturn(node.toString());
        JsonNode parsed = new JsonNodeTypeHandler().getNullableResult(rs, "metadata");
        assertThat(parsed.path("headingPath").get(0).asText()).isEqualTo("A");
        assertThat(parsed.path("chunkType").asText()).isEqualTo("child");
    }
}
